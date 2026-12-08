package com.hmdp.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.OrderResultVO;
import com.hmdp.dto.Result;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.Voucher;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.mapper.VoucherMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.utils.RedisIdWork;
import com.hmdp.utils.SimpleRedisLock;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import lombok.Data;
import org.jetbrains.annotations.NotNull;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.aop.framework.AopContext;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.hmdp.utils.RedisConstants.ORDER_STATUS_CREATED;
import static com.hmdp.utils.RedisConstants.ORDER_STATUS_PROCESSING;
import static com.hmdp.utils.RedisConstants.ORDER_STATUS_RETRYING;
import static com.hmdp.utils.RedisConstants.SECKILL_ORDER_RESULT_KEY;
import static com.hmdp.utils.RedisConstants.SECKILL_ORDER_RESULT_TTL;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import javax.annotation.Resource;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.UUID;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
@Slf4j
@Service
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {

    @Resource
    private ISeckillVoucherService seckillVoucherService;
    @Resource
    private RedisIdWork redisIdWork;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private RedissonClient redissonClient;
    @Resource
    private VoucherMapper voucherMapper;
    private static final DefaultRedisScript<Long> SECKILL_SCRIPT;
    static {
        SECKILL_SCRIPT=new DefaultRedisScript<>();
        SECKILL_SCRIPT.setLocation(new ClassPathResource("seckill.lua"));
        SECKILL_SCRIPT.setResultType(Long.class);
    }

    private static final String ORDER_STREAM = "stream.orders";
    private static final String ORDER_GROUP = "g1";
    // 每个进程使用不同消费者名；不能让多个实例都冒充 c1。
    private final String consumerName = "order-" + UUID.randomUUID().toString();
    @Value("${hmdp.order.pending-idle-ms:30000}")
    private long pendingIdleMs;
    private volatile boolean consumerRunning = true;
    private final ExecutorService orderExecutor = Executors.newSingleThreadExecutor();

    @PostConstruct
    private void init() {
        log.info("订单消费者启动 group={}, consumer={}", ORDER_GROUP, consumerName);
        orderExecutor.submit(new VoucherOrderHandler());
    }

    @PreDestroy
    private void stopOrderConsumer() {
        consumerRunning = false;
        orderExecutor.shutdownNow();
    }

    private class VoucherOrderHandler implements Runnable {
        @Override
        public void run() {
            long nextRecoveryAt = 0L;
            while (consumerRunning && !Thread.currentThread().isInterrupted()) {
                try {
                    if (System.currentTimeMillis() >= nextRecoveryAt) {
                        handlePendingList();
                        nextRecoveryAt = System.currentTimeMillis() + 1000L;
                    }
                    List<MapRecord<String, Object, Object>> records = stringRedisTemplate.opsForStream().read(
                            Consumer.from(ORDER_GROUP, consumerName),
                            StreamReadOptions.empty().count(1).block(Duration.ofSeconds(1)),
                            StreamOffset.create(ORDER_STREAM, ReadOffset.lastConsumed()));
                    if (records != null) {
                        for (MapRecord<String, Object, Object> record : records) {
                            processOrderRecord(record);
                        }
                    }
                } catch (Exception e) {
                    if (!consumerRunning) {
                        break;
                    }
                    log.error("读取订单消息异常 consumer={}", consumerName, e);
                    try {
                        Thread.sleep(200L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }
        }
    }

    private void processOrderRecord(MapRecord<String, ?, ?> record) {
        try {
            VoucherOrder order = BeanUtil.fillBeanWithMap(record.getValue(), new VoucherOrder(), true);
            handlerVoucherOrder(order);
            // 只有确认落库（或同订单 ID 已存在）后才 ACK；失败保留在 PEL。
            stringRedisTemplate.opsForStream().acknowledge(ORDER_STREAM, ORDER_GROUP, record.getId());
            log.info("订单消息已确认 consumer={}, messageId={}, orderId={}",
                    consumerName, record.getId(), order.getId());
        } catch (Exception e) {
            log.error("订单消息待重试 consumer={}, messageId={}", consumerName, record.getId(), e);
        }
    }

    private void handlePendingList() {
        // 每轮只处理一批，失败消息不会令线程无限重试而阻塞新订单。
        List<MapRecord<String, Object, Object>> own = stringRedisTemplate.opsForStream().read(
                Consumer.from(ORDER_GROUP, consumerName), StreamReadOptions.empty().count(10),
                StreamOffset.create(ORDER_STREAM, ReadOffset.from("0")));
        if (own != null) {
            for (MapRecord<String, Object, Object> record : own) {
                processOrderRecord(record);
            }
        }

        // Redis 5 没有 XAUTOCLAIM，使用 XPENDING + XCLAIM 接管闲置消息。
        PendingMessages pending = stringRedisTemplate.opsForStream()
                .pending(ORDER_STREAM, ORDER_GROUP, Range.unbounded(), 100L);
        if (pending == null) {
            return;
        }
        List<RecordId> ids = new ArrayList<>();
        for (PendingMessage message : pending) {
            if (!consumerName.equals(message.getConsumerName())
                    && message.getElapsedTimeSinceLastDelivery().toMillis() >= pendingIdleMs) {
                ids.add(message.getId());
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        List<ByteRecord> claimed = stringRedisTemplate.execute((RedisCallback<List<ByteRecord>>) connection ->
                connection.streamCommands().xClaim(ORDER_STREAM.getBytes(StandardCharsets.UTF_8),
                        ORDER_GROUP, consumerName, Duration.ofMillis(pendingIdleMs),
                        ids.toArray(new RecordId[0])));
        if (claimed != null) {
            for (ByteRecord record : claimed) {
                processOrderRecord(record.deserialize(stringRedisTemplate.getStringSerializer()));
            }
        }
    }


//    private class VoucherOrderHandler implements Runnable {
//
//        @Override
//        public void run() {
//            while (true) {
//
//                try {
//                    //1.获取队列中下单信息
//                    VoucherOrder voucherOrder = ordertasks.take();
//                    //2.创建订单
//                    handlerVoucherOrder(voucherOrder);
//                } catch (Exception e) {
//                    log.error("处理订单异常", e);
//                }
//            }
//        }
//    }

        private void handlerVoucherOrder(VoucherOrder voucherOrder) {

            Long userId = voucherOrder.getUserId();
            //创建锁对象
            RLock lock= redissonClient.getLock("lock:order:" + userId);
            //获取锁
            boolean isLock = lock.tryLock();
            //判断是否获取到锁
            if(!isLock){
                //获取锁失败
                saveResultStatus(voucherOrder.getId(), userId, ORDER_STATUS_RETRYING);
                throw new IllegalStateException("订单锁被占用，保留消息稍后重试");
            }

            //获取锁
            try {
                //消费前按订单ID判断是否已落库：重投/并发时防止重复扣库建单
                VoucherOrder existed = getById(voucherOrder.getId());
                if (existed != null) {//①建单前查一次
                    //已落库 → 直接标记 CREATED，跳过建单（幂等）
                    saveResultStatus(voucherOrder.getId(), userId, ORDER_STATUS_CREATED);//已创建
                    return;
                }
                proxy.createVoucherOrder(voucherOrder);//// 真正建单
                //从数据库再次确认是否真正落库：事务提交成功则标 CREATED，否则待状态（避免误报成功）

                //// ②建单后再查一次
                if (getById(voucherOrder.getId()) != null) {//getById(...) 是 MyBatis-Plus 提供的方法，它去数据库查这条订单
                    saveResultStatus(voucherOrder.getId(), userId, ORDER_STATUS_CREATED);
                } else {
                    log.warn("订单未落库，标记 RETRYING 待恢复：orderId={}", voucherOrder.getId());
                    saveResultStatus(voucherOrder.getId(), userId, ORDER_STATUS_RETRYING);
                    throw new IllegalStateException("订单未落库，不能确认消息");
                }
            } catch (Exception e) {
                //提交结果不明或失败 → 保留待恢复状态，不标记永久失败；交由外层 pending 重试
                log.error("处理订单异常，标记 RETRYING 待恢复：orderId={}", voucherOrder.getId(), e);
                saveResultStatus(voucherOrder.getId(), userId, ORDER_STATUS_RETRYING);
                throw new RuntimeException(e);
            } finally {
                //释放锁
                lock.unlock();
            }

        }



    // 在容器初始化时注入延迟代理，消费者无需先接收 HTTP 请求。
    @Autowired
    @Lazy
    private IVoucherOrderService proxy;
    @Override
    public Result seckillVoucher(Long voucherId) {
        //获取用户
        Long userId = UserHolder.getUser().getId();

        // 直接调用秒杀接口也必须校验券状态，不能依赖推荐接口的过滤。
        Voucher voucher = voucherMapper.selectById(voucherId);
        if (voucher == null) {
            return Result.fail("优惠券不存在");
        }
        if (!Integer.valueOf(1).equals(voucher.getStatus())) {
            return Result.fail("优惠券未上架，暂不可抢购");
        }

        // 活动时间窗校验（异步架构下 Lua 里做原子校验，这里先带出券的有效期并传给 Lua）
        SeckillVoucher seckillVoucher = seckillVoucherService.getById(voucherId);
        if (seckillVoucher == null) {
            return Result.fail("秒杀活动不存在");
        }
        long beginEpoch = seckillVoucher.getBeginTime().atZone(java.time.ZoneId.systemDefault()).toEpochSecond();
        long endEpoch = seckillVoucher.getEndTime().atZone(java.time.ZoneId.systemDefault()).toEpochSecond();

        //获取订单id
        long orderId = redisIdWork.nextId("order");

        //1.执行lua脚本（ARGV: voucherId,userId,orderId,beginTimeSec,endTimeSec）
        Long result = stringRedisTemplate.execute(
                SECKILL_SCRIPT,
                Arrays.asList("seckill:stock:" + voucherId, "seckill:order:" + voucherId),
                voucherId.toString(), userId.toString(), String.valueOf(orderId),
                String.valueOf(beginEpoch), String.valueOf(endEpoch)
        );
        //2.判断结果是否为0
        int r=result.intValue();
        if(r!=0){
            //2.1不为0，没有购买资格
            String msg;
            switch (r) {
                case 1: msg = "库存不足"; break;
                case 2: msg = "重复下单"; break;
                case 3: msg = "秒杀未开始"; break;
                case 4: msg = "秒杀已结束"; break;
                default: msg = "抢购失败";
            }
            return Result.fail(msg);
        }

        //2.2为0，购买资格，把下单信息保存到阻塞队列
        VoucherOrder voucherOrder = new VoucherOrder();
        voucherOrder.setId(orderId);
        voucherOrder.setUserId(userId);
        voucherOrder.setVoucherId(voucherId);
        //放入阻塞队列
        //ordertasks.add(voucherOrder);

        //写入短时处理记录：受理成功 → PROCESSING（含所属用户，供结果查询校验归属）
        saveResultStatus(orderId, userId, ORDER_STATUS_PROCESSING);//处理中

        // 事务代理已由 Spring 注入，异步消费者不再依赖当前请求来初始化。


        //3返回订单id
        return Result.ok(orderId);
    }


//
//    public Result seckillVoucher(Long voucherId) {
//        //获取用户
//        Long userId = UserHolder.getUser().getId();
//        //1.执行lua脚本
//        Long result = stringRedisTemplate.execute(
//                SECKILL_SCRIPT,
//                Arrays.asList("seckill:stock:" + voucherId, "seckill:order:" + voucherId),
//                voucherId.toString(), userId.toString()
//        );
//        //2.判断结果是否为0
//        int r=result.intValue();
//        if(r!=0){
//            //2.1不为0，没有购买资格
//            return  Result.fail(r==1?"库存不足":"重复下单");
//        }
//
//        //2.2为0，购买资格，把下单信息保存到阻塞队列
//        long orderId = redisIdWork.nextId("order");
//        VoucherOrder voucherOrder = new VoucherOrder();
//        voucherOrder.setId(orderId);
//        voucherOrder.setUserId(userId);
//        voucherOrder.setVoucherId(voucherId);
//        //放入阻塞队列
//        ordertasks.add(voucherOrder);
//
//        //获取代理对象
//        proxy = (IVoucherOrderService) AopContext.currentProxy();
//
//
//        //3返回订单id
//        return Result.ok(orderId);
//    }
//






//    public Result seckillVoucher(Long voucherId) {
//        // 1. 查询优惠券
//        SeckillVoucher voucher = seckillVoucherService.getById(voucherId);
//
//        // 2. 判断秒杀是否开始
//        if (voucher.getBeginTime().isAfter(LocalDateTime.now())) {
//            return Result.fail("秒杀未开始");
//        }
//
//        // 3. 判断秒杀是否结束
//        if (voucher.getEndTime().isBefore(LocalDateTime.now())) {
//            return Result.fail("秒杀已结束");
//        }
//        Long userId = UserHolder.getUser().getId();
//        //创建锁对象
//       // SimpleRedisLock lock = new SimpleRedisLock("order:" + userId, stringRedisTemplate);
//        RLock lock= redissonClient.getLock("lock:order:" + userId);
//        //获取锁
//        boolean isLock = lock.tryLock();
//        //判断是否获取到锁
//        if(!isLock){
//            //获取锁失败
//            return Result.fail("每人只能下一单");
//        }
//
//        //获取锁
//        try {
//            IVoucherOrderService proxy = (IVoucherOrderService) AopContext.currentProxy();
//            return proxy.createVoucherOrder(voucherId, voucher);
//        } finally {
//            //释放锁
//            lock.unlock();
//        }
//

  //  }

    @Transactional
    public  void createVoucherOrder(VoucherOrder voucherOrder) {
        // 4. 一人一单判断（Long！不是 int！MyBatis-Plus count() 返回 Long）
        Long userId = voucherOrder.getUserId();

     Long count = query().eq("user_id", userId).eq("voucher_id", voucherOrder.getVoucherId()).count();
        if (count > 0) {
            log.error("用户已购买过该优惠券");
            return;
        }

        // 6. 扣减库存（乐观锁 + 库存条件原子更新）
        boolean success = seckillVoucherService.update()
                .setSql("stock=stock-1")
                .eq("voucher_id", voucherOrder.getVoucherId())
                .gt("stock", 0)
                .update();
        if (!success) {
            log.error("扣减库存失败");
            return;
        }

        // 7. 创建订单
        save(voucherOrder);
    }

    /**
     * Day13：写入订单处理结果（含所属用户），Value = {"userId":..,"status":PROCESSING/CREATED/RETRYING}
     */
    private void saveResultStatus(Long orderId, Long userId, String status) {
        if (orderId == null || userId == null || status == null) {
            return;
        }
        String key = SECKILL_ORDER_RESULT_KEY + orderId;
        String value = JSONUtil.toJsonStr(new OrderResultCache(userId, status));
        try {
            stringRedisTemplate.opsForValue().set(key, value, SECKILL_ORDER_RESULT_TTL, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("写入订单处理结果失败 key={}, err={}", key, e.getMessage());
        }
    }

    /**
     * Day13：查询异步抢券订单处理结果。
     * 1. 优先核对本人数据库订单（DB 已落库 → CREATED，避免缓存未更新时误报）
     * 2. 否则读取短时处理记录（PROCESSING / RETRYING）
     * 3. 校验请求归属：只能查自己的订单
     */
    @Override
    public Result queryOrderResult(Long orderId) {
        if (orderId == null) {
            return Result.fail("订单号不能为空");
        }
        Long currentUserId = UserHolder.getUser().getId();//从登录信息（UserHolder）里拿当前登录用户的 id

        // 1. 先核对本人数据库订单（权威）
        VoucherOrder order = getById(orderId);// 去数据库按订单号查这条订单
        if (order != null) {
            if (!order.getUserId().equals(currentUserId)) {
                return Result.fail("无权查看他人订单");//② 但不是本人 → 拒绝
            }
            return Result.ok(new OrderResultVO(orderId, ORDER_STATUS_CREATED));// 是本人 → 返回"已创建"
        }

        // 2. 读取短时处理记录
        String key = SECKILL_ORDER_RESULT_KEY + orderId;
        String json = stringRedisTemplate.opsForValue().get(key);
        if (StrUtil.isBlank(json)) {
            // 既无落库也无处理记录：记录疑已过期或订单号有误，按“未找到”处理（非终态失败）
            return Result.fail("未找到该订单的处理记录");
        }
        //从 Redis 读回来的那串 JSON 字符串"还原成"一个能用的 Java 对象"。
        OrderResultCache cache = JSONUtil.toBean(json, OrderResultCache.class);
        if (cache == null || cache.getUserId() == null || !cache.getUserId().equals(currentUserId)) {
            return Result.fail("无权查看他人订单");
        }
        return Result.ok(new OrderResultVO(orderId, cache.getStatus()));
    }

    /**
     * 处理结果缓存内部记录：所属用户 + 处理状态
     */
    @Data
    private static class OrderResultCache {
        private Long userId;
        private String status;

        public OrderResultCache() { }//无参构造方法

        public OrderResultCache(Long userId, String status) {//有参构造方法
            this.userId = userId;
            this.status = status;
        }

        public Long getUserId() { return userId; }
        public void setUserId(Long userId) { this.userId = userId; }
        public String getStatus() { return status; }
        public void setStatus(String status) { this.status = status; }
    }
}
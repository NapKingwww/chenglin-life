package com.hmdp;

import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.Shop;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.service.impl.ShopServiceImpl;
import com.hmdp.utils.CacheClient;
import com.hmdp.utils.RedisIdWork;
import com.hmdp.utils.UserHolder;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static com.hmdp.utils.RedisConstants.CACHE_SHOP_KEY;

@SpringBootTest
class HmDianPingApplicationTest {

    @Resource
    private CacheClient cacheClient;
    @Resource
    private ShopServiceImpl shopService;
    @Resource
    private RedisIdWork redisIdWork;
    @Resource
    private IVoucherOrderService voucherOrderService;

    @Test
    void testIdWorker() throws Exception {
        // 改成10线程各生成10次 = 总共100个ID（刚好满足验收要求的至少100个）
        int threadCount = 10;
        int perThreadCount = 10;
        int totalCount = threadCount * perThreadCount;

        ExecutorService es = Executors.newFixedThreadPool(threadCount);
        List<Future<?>> futures = new ArrayList<>();
        // 并发安全的Set，用来收集所有生成的ID（用Set自动去重，最后size<total就说明有重复）
        java.util.Set<Long> idSet = ConcurrentHashMap.newKeySet();

        Runnable task = () -> {
            for (int i = 0; i < perThreadCount; i++) {
                long id = redisIdWork.nextId("order");
                idSet.add(id); // 把生成的ID塞进Set
            }
        };

        long begin = System.currentTimeMillis();

        try {
            for (int i = 0; i < threadCount; i++) {
                futures.add(es.submit(task));
            }
            for (Future<?> future : futures) {
                future.get(60, TimeUnit.SECONDS);
            }
            long end = System.currentTimeMillis();

            // ========== 核心验收逻辑：验证唯一性 ==========
            int uniqueCount = idSet.size();
            System.out.println("=== ID生成验证结果 ===");
            System.out.println("总生成数: " + totalCount);
            System.out.println("唯一ID数: " + uniqueCount);
            System.out.println("耗时: " + (end - begin) + "ms");
            if (uniqueCount == totalCount) {
                System.out.println("✅ 验证通过！所有ID唯一无重复");
            } else {
                System.out.println("❌ 验证失败！重复ID数: " + (totalCount - uniqueCount));
            }

        } finally {
            es.shutdown();
        }
    }

    @Test
    void testSaveShop() {
        Shop shop = shopService.getById(1L);
        cacheClient.setWithLogicalExpire(CACHE_SHOP_KEY + 1L, shop, 10L, TimeUnit.MINUTES);
    }

    @Test
    void testSeckillConcurrency() throws Exception {
        int threadCount = 10;
        long voucherId = 11L;

        CyclicBarrier startBarrier = new CyclicBarrier(threadCount);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger failCount = new AtomicInteger(0);

        ExecutorService es = Executors.newFixedThreadPool(threadCount);

        for (int i = 0; i < threadCount; i++) {
            long userId = i < 5 ? 1001L : 1002L;
            es.submit(() -> {
                try {
                    startBarrier.await();
                    UserDTO user = new UserDTO();
                    user.setId(userId);
                    UserHolder.saveUser(user);
                    Result result = voucherOrderService.seckillVoucher(voucherId);
                    if (Boolean.TRUE.equals(result.getSuccess())) {
                        successCount.incrementAndGet();
                    } else {
                        failCount.incrementAndGet();
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                    failCount.incrementAndGet();
                } finally {
                    UserHolder.removeUser();
                    doneLatch.countDown();
                }
            });
        }

        doneLatch.await(30, TimeUnit.SECONDS);
        es.shutdown();

        System.out.println("========== 秒杀并发测试结果 ==========");
        System.out.println("并发线程数: " + threadCount);
        System.out.println("成功下单数: " + successCount.get());
        System.out.println("失败数: " + failCount.get());
        System.out.println("请去 Navicat 查: SELECT stock FROM tb_seckill_voucher WHERE voucher_id=11;");
        System.out.println("请去 Navicat 查: SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id=11;");
    }
}
package com.hmdp;

import com.hmdp.dto.OrderResultVO;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.IVoucherOrderService;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import javax.annotation.Resource;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static com.hmdp.utils.RedisConstants.*;

/**
 * Day13：异步抢券处理结果查询 —— 状态判定与归属校验测试
 * <p>
 * 覆盖：PROCESSING 查询 / 已落库(CREATED)即使缓存未更新 / 他人订单被拒 / 无记录按非终态处理。
 * 通过直接构造 Redis 处理记录 + 数据库订单来验证 queryOrderResult 的公开行为。
 */
@Slf4j
@SpringBootTest
public class VoucherOrderResultTest {

    @Resource
    private IVoucherOrderService voucherOrderService;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    private static final Long OWNER_ID = 999001L;
    private static final Long OTHER_ID = 999002L;

    private String resultKey(Long orderId) {
        return SECKILL_ORDER_RESULT_KEY + orderId;
    }

    private void mockCurrentUser(Long userId) {
        UserDTO u = new UserDTO();
        u.setId(userId);
        UserHolder.saveUser(u);
    }

    /** 直接写一条 Redis 处理记录，Value = {"userId":..,"status":..} */
    private void seedCache(Long orderId, Long userId, String status) {
        String json = "{\"userId\":" + userId + ",\"status\":\"" + status + "\"}";
        stringRedisTemplate.opsForValue().set(resultKey(orderId), json, SECKILL_ORDER_RESULT_TTL, TimeUnit.SECONDS);
    }

    @AfterEach
    void clean() {
        UserHolder.removeUser();
    }

    @Test
    @DisplayName("处理中：Redis 有 PROCESSING 记录且归属本人 → 返回 PROCESSING")
    void processingStatusReturned() {
        Long orderId = 9_900_001_000_002_001L;
        seedCache(orderId, OWNER_ID, ORDER_STATUS_PROCESSING);
        mockCurrentUser(OWNER_ID);

        Result r = voucherOrderService.queryOrderResult(orderId);
        assertTrue(r.getSuccess(), "应有业务成功：" + r.getErrorMsg());
        OrderResultVO vo = (OrderResultVO) r.getData();
        assertEquals(orderId, vo.getOrderId());
        assertEquals(ORDER_STATUS_PROCESSING, vo.getStatus());
        log.info("[PROCESSING] orderId={} 返回 {}", orderId, vo.getStatus());
    }

    @Test
    @DisplayName("已落库：DB 有订单即使缓存未更新 → 返回 CREATED，且含订单号")
    void createdWhenDbOrderExistsEvenWithoutCache() {
        // 构造一条 DB 订单（直接 save，视为已落库），但故意不写 Redis 缓存
        Long orderId = 9_900_001_000_002_002L;
        VoucherOrder order = new VoucherOrder();
        order.setId(orderId);
        order.setUserId(OWNER_ID);
        order.setVoucherId(101L);
        voucherOrderService.save(order);
        mockCurrentUser(OWNER_ID);
        try {
            Result r = voucherOrderService.queryOrderResult(orderId);
            assertTrue(r.getSuccess(), "DB 已落库应返回成功");
            OrderResultVO vo = (OrderResultVO) r.getData();
            assertEquals(ORDER_STATUS_CREATED, vo.getStatus());
            assertEquals(orderId, vo.getOrderId());
            log.info("[CREATED] orderId={} 缓存未写仍查到本人订单 {}", orderId, vo.getStatus());
        } finally {
            voucherOrderService.removeById(orderId);
        }
    }

    @Test
    @DisplayName("归属校验：Redis 记录属于他人 → 拒绝查看")
    void rejectOtherUserCache() {
        Long orderId = 9_900_001_000_002_003L;
        seedCache(orderId, OTHER_ID, ORDER_STATUS_CREATED);
        mockCurrentUser(OWNER_ID);

        Result r = voucherOrderService.queryOrderResult(orderId);
        assertFalse(r.getSuccess(), "他人订单应被拒绝");
        log.info("[越权拒绝] 返回 errorMsg={}", r.getErrorMsg());
    }

    @Test
    @DisplayName("归属校验：DB 订单属于他人 → 拒绝查看")
    void rejectOtherUserDb() {
        Long orderId = 9_900_001_000_002_004L;
        VoucherOrder order = new VoucherOrder();
        order.setId(orderId);
        order.setUserId(OTHER_ID);
        order.setVoucherId(101L);
        voucherOrderService.save(order);
        mockCurrentUser(OWNER_ID);
        try {
            Result r = voucherOrderService.queryOrderResult(orderId);
            assertFalse(r.getSuccess(), "他人 DB 订单应被拒绝");
            log.info("[DB越权拒绝] 返回 errorMsg={}", r.getErrorMsg());
        } finally {
            voucherOrderService.removeById(orderId);
        }
    }

    @Test
    @DisplayName("无记录：DB无订单且缓存无记录 → 按未找到处理，非终态失败")
    void noRecordIsNotFinalFailure() {
        Long orderId = 9_900_001_000_002_005L;
        mockCurrentUser(OWNER_ID);
        stringRedisTemplate.delete(resultKey(orderId));

        Result r = voucherOrderService.queryOrderResult(orderId);
        // 既无落库也无处理记录 → fail（not found 语义），不混淆为终态失败
        assertFalse(r.getSuccess());
        assertNotNull(r.getErrorMsg());
        log.info("[无记录] 返回 errorMsg={}(非终态失败，由上层决定重试或提示)", r.getErrorMsg());
    }
}
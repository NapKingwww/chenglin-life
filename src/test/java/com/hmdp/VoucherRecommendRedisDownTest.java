package com.hmdp;

import com.hmdp.dto.RecommendQuery;
import com.hmdp.dto.Result;
import com.hmdp.dto.VoucherRecommendVO;
import com.hmdp.service.IVoucherRecommendService;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.redis.core.StringRedisTemplate;

import javax.annotation.Resource;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Day12：Redis 不可用时的降级行为测试（独立类，避免影响连真实 Redis 的缓存测试）。
 * <p>
 * 用 @MockBean 替换 StringRedisTemplate，让所有读写抛异常，
 * 验证 recommend 在 Redis 挂掉时「降级查库、正常返回业务结果、不报错」。
 */
@Slf4j
@SpringBootTest
public class VoucherRecommendRedisDownTest {

    @Resource
    private IVoucherRecommendService recommendService;

    @MockBean
    private StringRedisTemplate stringRedisTemplate;

    private List<VoucherRecommendVO> recommend(String scene, int budget) {
        RecommendQuery q = new RecommendQuery();
        q.setScene(scene);
        q.setBudget(budget);
        q.setPage(1);
        q.setPageSize(100);
        Result r = recommendService.recommend(q);
        // 关键断言：Redis 挂了也必须返回业务成功，不能抛异常/不能失败
        assertTrue(r.getSuccess(), "Redis 不可用时应降级查库并返回业务成功：" + r.getErrorMsg());
        return (List<VoucherRecommendVO>) r.getData();
    }

    @Test
    @DisplayName("Redis 不可用：读缓存抛异常仍降级查库，返回正常候选集")
    void redisDownReadStillDegradeToDb() {
        // 前置：仅当真实数据能查出 jucan 才断言（避免因种子数据缺失而误判）
        // 说明：因 @MockBean 替换了 Redis，写缓存也会抛异常，但 should 返回数据而非报错
        List<VoucherRecommendVO> list = recommend("jucan", 20);
        // 若 DB 能给出候选（正常情况）则非空；若 DB 也空，则列表为空但 success 仍 true
        // 这里用 succeed + 无异常作为主断言（已在上方 assertTrue），数据非空与否取决于 DB 种子
        assumeTrue(!list.isEmpty(), "DB 应存在 jucan 候选（种子数据），否则后续断言无效");
        assertTrue(list.stream().anyMatch(v -> v.getVoucherId() == 100L), "降级查库后 100 应仍入选");
        log.info("[Redis 不可用] 降级查库成功，返回 {} 条候选", list.size());
    }

    @Test
    @DisplayName("Redis 不可用：连续请求不因 Redis 失败抛出异常，仍走业务")
    void redisDownMultipleCalls() {
        // 重复调用，确保降级路径本身稳定、不抛异常
        for (int i = 0; i < 3; i++) {
            List<VoucherRecommendVO> list = recommend("jucan", 20);
            assertNotNull(list, "降级返回的列表不应为 null");
        }
        log.info("[Redis 不可用] 连续 3 次请求均正常返回，未抛异常");
    }
}
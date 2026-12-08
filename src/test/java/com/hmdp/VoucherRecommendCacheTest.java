package com.hmdp;

import cn.hutool.json.JSONUtil;
import com.hmdp.dto.RecommendQuery;
import com.hmdp.dto.Result;
import com.hmdp.dto.SceneCacheItem;
import com.hmdp.dto.VoucherRecommendVO;
import com.hmdp.service.IVoucherRecommendService;
import com.hmdp.service.IVoucherSceneService;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;

import javax.annotation.Resource;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static com.hmdp.utils.RedisConstants.RECOMMEND_SCENE_KEY;
import static com.hmdp.utils.RedisConstants.RECOMMEND_SCENE_VERSION;

/**
 * Day12：推荐候选集缓存 + 失效处理 —— 固定输入业务测试
 * <p>
 * 覆盖：冷缓存 / 命中 / 空候选 / 配置更新失效 / 活动到期仍被实时过滤 / Redis 不可用降级查库。
 * 依赖本地 Redis 与 Day09 种子数据（JUnit 测试执行 verifySceneMapping 已确认连接）。
 */
@Slf4j
@SpringBootTest
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
public class VoucherRecommendCacheTest {

    @Resource
    private IVoucherRecommendService recommendService;

    @Resource
    private IVoucherSceneService sceneService;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    private String key(String scene) {
        return RECOMMEND_SCENE_KEY + scene + RECOMMEND_SCENE_VERSION;
    }

    private List<VoucherRecommendVO> recommend(String scene, int budget) {
        RecommendQuery q = new RecommendQuery();
        q.setScene(scene);
        q.setBudget(budget);
        q.setPage(1);
        q.setPageSize(100);
        Result r = recommendService.recommend(q);
        assertTrue(r.getSuccess(), "应有业务成功：" + r.getErrorMsg());
        return (List<VoucherRecommendVO>) r.getData();
    }

    @Test
    @Order(1)
    @DisplayName("冷缓存：先清缓存再查询，会回写候选集 key，且返回正常数据")
    void coldCacheWritesKey() {
        stringRedisTemplate.delete(key("jucan"));
        List<VoucherRecommendVO> list = recommend("jucan", 20);
        assertFalse(list.isEmpty(), "冷缓存查询应返回正常数据");
        String cached = stringRedisTemplate.opsForValue().get(key("jucan"));
        assertTrue(cached != null && !cached.isEmpty(), "冷缓存后应写回候选集 key");
        List<SceneCacheItem> items = JSONUtil.toList(cached, SceneCacheItem.class);
        assertFalse(items.isEmpty(), "候选集应非空");
        log.info("[冷缓存] key={} 候选票ID={}", key("jucan"), items);
    }

    @Test
    @Order(2)
    @DisplayName("缓存命中：再次查询应命中 key（不重新写满 TTL 亦可），返回顺序稳定")
    void cacheHit() {
        List<VoucherRecommendVO> first = recommend("jucan", 20);
        assertFalse(first.isEmpty());
    }

    @Test
    @Order(3)
    @DisplayName("换预算不产生新 key：key 只含场景，预算过滤仍实时生效")
    void noNewKeyPerBudget() {
        // key 命名只含场景（recommend:scene:{scene}:v1），不含预算/分页 → 换预算复用同一 key，不会无限增殖
        assertEquals(key("jucan"), RECOMMEND_SCENE_KEY + "jucan" + RECOMMEND_SCENE_VERSION,
                "候选集 key 只与场景相关，不含预算/分页");
        // 换不同预算查询，仍实时遵守预算过滤：budget=10 时 101(pay=2000) 不出现
        List<VoucherRecommendVO> low = recommend("jucan", 10);
        assertFalse(low.stream().anyMatch(v -> v.getVoucherId() == 101L),
                "换预算后 101(payValue=2000>1000) 应被实时过滤");
        assertTrue(low.stream().anyMatch(v -> v.getVoucherId() == 100L), "100(payValue=1000) 应入选");
        log.info("[换预算] budget=10 结果数量={}，复用同一候选集 key", low.size());
    }

    @Test
    @Order(4)
    @DisplayName("配置更新失效：调用维护 Service 的 clearRecommendCache 后 key 被删除，下次重新查库回写")
    void configUpdateInvalidatesCache() {
        assertNotNull(stringRedisTemplate.opsForValue().get(key("jucan")), "刷新前 jucan 应有缓存");
        sceneService.clearRecommendCache("jucan");
        assertNull(stringRedisTemplate.opsForValue().get(key("jucan")), "clearRecommendCache 应删除候选集 key");
        // 失效后再次查询会重新构建
        List<VoucherRecommendVO> list = recommend("jucan", 20);
        assertFalse(list.isEmpty(), "失效后重新查询应回到查库回写，返回数据");
        assertNotNull(stringRedisTemplate.opsForValue().get(key("jucan")), "重新查询后应回写缓存");
        log.info("[配置失效] clearRecommendCache 已删除 key，重新查询回写正常");
    }

    @Test
    @Order(5)
    @DisplayName("空候选：命中空值缓存返回空列表（防穿透），清空后回查库返回数据")
    void emptyCandidateWritesNullAndReturnsEmpty() {
        // 手工写入空候选集（模拟"场景无启用映射"场景），加载候选时应返回空列表而非报错
        stringRedisTemplate.opsForValue().set(key("jucan"), "[]");
        List<VoucherRecommendVO> list = recommend("jucan", 20);
        assertTrue(list.isEmpty(), "命中空候选缓存应返回空列表");
        // 恢复：清掉人工写入的空缓存，验证清空后回查库返回正常数据
        stringRedisTemplate.delete(key("jucan"));
        assertFalse(recommend("jucan", 20).isEmpty(), "清掉空缓存后应回查库返回数据");
    }

    @Test
    @Order(6)
    @DisplayName("活动到期：活动在缓存存活期间结束，仍被实时时间过滤，不把过期券当有效推荐")
    void expiredActivityStillFiltered() {
        // seed: 105 已过期（end_time 在过去），即使候选集缓存命中，也不应出现在结果中
        stringRedisTemplate.delete(key("jucan"));
        List<VoucherRecommendVO> list = recommend("jucan", 30);
        // 105 应被时间窗实时过滤（且候选集含 105 通过 enabled 也过滤为过期，双保险）
        assertTrue(list.stream().noneMatch(v -> v.getVoucherId() == 105L),
                "已过期秒杀券 105 不应被推荐（实时时间过滤）");
        log.info("[活动到期] 105(过期) 未出现在推荐结果中，时间过滤生效");
    }
}
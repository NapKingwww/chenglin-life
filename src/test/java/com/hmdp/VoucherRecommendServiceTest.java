package com.hmdp;

import com.hmdp.dto.RecommendQuery;
import com.hmdp.dto.Result;
import com.hmdp.dto.VoucherRecommendVO;
import com.hmdp.service.IVoucherRecommendService;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Day11：可解释排序 + 推荐理由 —— 固定输入的业务测试
 * <p>
 * 依赖 Day09 种子数据（tb_voucher id 100~107）：
 *  - 100：payValue=1000, actualValue=1100, 场景 聚餐(pri=1)/约会(pri=2)
 *  - 101：payValue=2000, actualValue=2400, 聚餐(pri=1)
 *  - 103：payValue=8000（超预算80元），聚餐(pri=1)
 *  - 104：停用（enabled=0），不得出现
 *  - 105：秒杀已过期，不得出现
 *  - 106：库存0，不得出现
 *  - 107：买5元，仅低预算场景
 */
@Slf4j
@SpringBootTest
public class VoucherRecommendServiceTest {

    @Resource
    private IVoucherRecommendService recommendService;

    @SuppressWarnings("unchecked")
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

    // ---- 验收1：预设数据手算排序，结果与接口一致；相同输入返回稳定顺序 ----

    @Test
    @DisplayName("验收1a：聚餐+预算20元 手算 → 101(折扣0.833) 排在 100(折扣0.909) 前")
    void dinnerOrderByDiscount() {
        List<VoucherRecommendVO> list = recommend("jucan", 20);
        log.info("jucan/budget=20 推荐顺序：{}", ids(list));
        // 手算：101 ratio=2000/2400=0.833 < 100 ratio=1000/1100=0.909
        assertFalse(list.isEmpty());
        assertEquals(101L, list.get(0).getVoucherId(), "折扣更小者应排在前面");
        assertEquals(100L, list.get(1).getVoucherId());
    }

    @Test
    @DisplayName("验收1b：相同输入连续两次，返回顺序稳定（同分用券ID最终保序）")
    void stableOrderForSameInput() {
        List<VoucherRecommendVO> first = recommend("jucan", 20);
        List<VoucherRecommendVO> second = recommend("jucan", 20);
        assertEquals(ids(first), ids(second), "相同输入应返回一致顺序");
    }

    // ---- 验收2：每条推荐理由都能对应实际字段和规则 ----

    @Test
    @DisplayName("验收2：SCENE_MATCH 恒在，预算内含 BUDGET_OK，有折扣含 SAVING_AMOUNT，且文本可对应字段")
    void reasonMapsToRules() {
        List<VoucherRecommendVO> list = recommend("jucan", 20);
        assertFalse(list.isEmpty());
        for (VoucherRecommendVO vo : list) {
            // 每条都必含场景命中
            assertTrue(vo.getReasonCodes().contains("SCENE_MATCH"),
                    "理由编码应含 SCENE_MATCH，实际：" + vo.getReasonCodes());
            // 预算内：payValue <= 20元 → 必含 BUDGET_OK
            boolean inBudget = vo.getPayValue() <= 2000L;
            assertEquals(inBudget, vo.getReasonCodes().contains("BUDGET_OK"),
                    "BUDGET_OK 应该与 payValue<=预算 一致");
            // 有真实节省：actualValue > payValue → SAVING_AMOUNT
            boolean hasSaving = vo.getActualValue() != null && vo.getActualValue() > vo.getPayValue();
            assertEquals(hasSaving, vo.getReasonCodes().contains("SAVING_AMOUNT"),
                    "SAVING_AMOUNT 应该与 actualValue>payValue 一致");
            // 理由文本非空且可读
            assertNotNull(vo.getReason());
            assertFalse(vo.getReason().isEmpty());
            log.info("理由示例 -> [{}] {}", vo.getVoucherId(), vo.getReason());
        }
    }

    // ---- 验收3：分页不漏项、不重复（先全量排序再分页的根本保证） ----

    @Test
    @DisplayName("验收3：逐页翻完拼接 = 全量数据，无重复无遗漏，且每页顺序是全局排序的子序列")
    void paginationNoDupNoMiss() {
        // 全量
        List<VoucherRecommendVO> all = recommend("jucan", 30);
        if (all.isEmpty()) {
            return; // 无数据时断言无意义
        }
        // 用 max seq 重新取全量（pageSize 足够大）
        List<VoucherRecommendVO> full = new ArrayList<>();
        int page = 1, pageSize = 2;
        while (true) {
            RecommendQuery q = new RecommendQuery();
            q.setScene("jucan");
            q.setBudget(30);
            q.setPage(page);
            q.setPageSize(pageSize);
            Result r = recommendService.recommend(q);
            assertTrue(r.getSuccess());
            List<VoucherRecommendVO> chunk = (List<VoucherRecommendVO>) r.getData();
            if (chunk.isEmpty()) {
                break;
            }
            // 每一页都不能有重复 id
            assertUnique(chunk, "单页内不应有重复");
            full.addAll(chunk);
            page++;
        }
        assertEquals(all.size(), full.size(), "逐页拼接长度应等于全量长度，无遗漏");
        // 拼接后全局也无重复
        assertUnique(full, "翻页拼接后不应有重复");
        assertEquals(ids(all), ids(full.subList(0, all.size())),
                "分页顺序应是全量排序的子序列（先全量排序再分页）");
    }

    // ---- 验收：预算边界 ----

    @Test
    @DisplayName("预算边界：budget=10元 时 payValue=1000(100) 入选、payValue=2000(101) 被过滤")
    void budgetBoundary() {
        List<VoucherRecommendVO> list = recommend("jucan", 10);
        Set<Long> idSet = idset(list);
        assertFalse(list.isEmpty(), "应有预算内的券");
        assertTrue(idSet.containsAll(java.util.Set.of(100L)), "100(payValue=1000<=1000) 应入选");
        assertFalse(idSet.contains(101L), "101(payValue=2000>1000) 应被过滤");
    }

    // ---- 验收：多场景映射去重 + 空结果 ----

    @Test
    @DisplayName("验收：多场景映射去重（100 同时配聚餐/约会，单场景查询只出现一次）")
    void multiSceneNoDuplicate() {
        List<VoucherRecommendVO> jucan = recommend("jucan", 50);
        List<VoucherRecommendVO> yuehui = recommend("yuehui", 50);
        assertEquals(1L, jucan.stream().filter(v -> v.getVoucherId() == 100L).count(),
                "聚餐场景下 100 只应出现一次");
        assertEquals(1L, yuehui.stream().filter(v -> v.getVoucherId() == 100L).count(),
                "约会场景下 100 只应出现一次");
    }

    @Test
    @DisplayName("验收：无匹配场景返回空列表，且 success=true")
    void emptyResultIsEmptyList() {
        // lowbudget 场景下只有 107（payValue=500=5元），budget=2元 时无任何券在预算内
        Result r = recommendService.recommend(buildQuery("diyusuan", 2));
        assertTrue(r.getSuccess());
        assertTrue(r.getData() instanceof List);
        assertTrue(((List<?>) r.getData()).isEmpty(), "无匹配应返回空列表而非 null/补位");
    }

    // ---- helpers ----

    private RecommendQuery buildQuery(String scene, int budget) {
        RecommendQuery q = new RecommendQuery();
        q.setScene(scene);
        q.setBudget(budget);
        q.setPage(1);
        q.setPageSize(100);
        return q;
    }

    private List<Long> ids(List<VoucherRecommendVO> list) {
        return list.stream().map(VoucherRecommendVO::getVoucherId).collect(java.util.stream.Collectors.toList());
    }

    private Set<Long> idset(List<VoucherRecommendVO> list) {
        return new HashSet<>(ids(list));
    }

    private void assertUnique(List<VoucherRecommendVO> list, String msg) {
        Set<Long> seen = new HashSet<>();
        for (VoucherRecommendVO v : list) {
            assertTrue(seen.add(v.getVoucherId()), msg + "：发现重复 id=" + v.getVoucherId());
        }
    }
}
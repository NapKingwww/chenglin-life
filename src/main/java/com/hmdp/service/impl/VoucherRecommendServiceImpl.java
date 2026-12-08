package com.hmdp.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.RecommendQuery;
import com.hmdp.dto.Result;
import com.hmdp.dto.SceneCacheItem;
import com.hmdp.dto.VoucherRecommendVO;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.Voucher;
import com.hmdp.entity.VoucherScene;
import com.hmdp.mapper.VoucherSceneMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherRecommendService;
import com.hmdp.service.IVoucherService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static com.hmdp.utils.RedisConstants.RECOMMEND_SCENE_KEY;
import static com.hmdp.utils.RedisConstants.RECOMMEND_SCENE_NULL_TTL;
import static com.hmdp.utils.RedisConstants.RECOMMEND_SCENE_TTL;
import static com.hmdp.utils.RedisConstants.RECOMMEND_SCENE_VERSION;

/**
 * 优惠券场景推荐 服务实现类
 * 本版只推荐正在进行的秒杀券，不做复杂排序或缓存
 *
 * @author hmdp
 * @since 2026-10-29
 */
@Slf4j
@Service
public class VoucherRecommendServiceImpl extends ServiceImpl<VoucherSceneMapper, VoucherScene> implements IVoucherRecommendService {

    /**
     * 场景白名单：场景编码 -> 展示名称
     */
    private static final Map<String, String> SCENE_WHITELIST = new HashMap<>();

    /**
     * 场景别名映射：别名 -> 标准场景编码
     */
    private static final Map<String, String> SCENE_ALIAS = new HashMap<>();

    static {
        SCENE_WHITELIST.put("jucan", "聚餐");
        SCENE_WHITELIST.put("yuehui", "约会");
        SCENE_WHITELIST.put("diyusuan", "低预算");

        SCENE_ALIAS.put("dinner", "jucan");
        SCENE_ALIAS.put("date", "yuehui");
        SCENE_ALIAS.put("lowbudget", "diyusuan");
        SCENE_ALIAS.put("low_budget", "diyusuan");
    }

    private static final int MAX_PAGE_SIZE = 100;

    @Resource
    private IVoucherService voucherService;

    @Resource
    private ISeckillVoucherService seckillVoucherService;

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Override
    public Result recommend(RecommendQuery query) {
        // 1. 参数校验
        Result validateResult = validate(query);
        if (validateResult != null) {
            return validateResult;
        }

        // 2. 场景标准化
        String sceneCode = normalizeScene(query.getScene());

        // 3. 预算：元 -> 分
        long budgetFen = query.getBudget() * 100L;

        // 4. 读取缓存候选集（场景 -> 券ID + 优先级）；缓存不含预算/分页，换预算不会产生新 key
        List<SceneCacheItem> candidates = loadSceneCandidates(sceneCode);
        if (candidates == null || candidates.isEmpty()) {
            return Result.ok(Collections.emptyList(), 0L);
        }
        // 按优先级排序后的 voucherId 列表（顺序与缓存一致，即与数据库配置一致）
        List<Long> voucherIds = candidates.stream()
                .map(SceneCacheItem::getVoucherId)
                .collect(Collectors.toList());

        // 5. 批量查询优惠券：秒杀券 + 上架 + 预算内（预算过滤保持实时，不缓存）
        List<Voucher> vouchers = voucherService.list(new LambdaQueryWrapper<Voucher>()
                .in(Voucher::getId, voucherIds)
                .eq(Voucher::getType, 1)
                .eq(Voucher::getStatus, 1)
                .le(Voucher::getPayValue, budgetFen));

        if (vouchers == null || vouchers.isEmpty()) {
            return Result.ok(Collections.emptyList(), 0L);
        }
        Map<Long, Voucher> voucherMap = vouchers.stream()
                .collect(Collectors.toMap(Voucher::getId, v -> v, (a, b) -> a));

        // 6. 批量查询秒杀信息：有库存 + 正在进行（时间与库存过滤保持实时，不缓存）
        LocalDateTime now = LocalDateTime.now();
        List<SeckillVoucher> seckills = seckillVoucherService.list(new LambdaQueryWrapper<SeckillVoucher>()
                .in(SeckillVoucher::getVoucherId, voucherIds)
                .gt(SeckillVoucher::getStock, 0)
                .le(SeckillVoucher::getBeginTime, now)
                .ge(SeckillVoucher::getEndTime, now));

        if (seckills == null || seckills.isEmpty()) {
            return Result.ok(Collections.emptyList(), 0L);
        }
        Map<Long, SeckillVoucher> seckillMap = seckills.stream()
                .collect(Collectors.toMap(SeckillVoucher::getVoucherId, s -> s, (a, b) -> a));

        // priority 映射：voucherId -> priority（来自缓存候选集，顺序稳定）
        Map<Long, Integer> priorityMap = candidates.stream()
                .collect(Collectors.toMap(SceneCacheItem::getVoucherId, SceneCacheItem::getPriority, (a, b) -> a));

        // 7. 组装结果：按场景配置的 voucherId 顺序遍历，两张表都命中才入选
        List<VoucherRecommendVO> voList = new ArrayList<>();
        for (Long voucherId : voucherIds) {
            Voucher voucher = voucherMap.get(voucherId);
            SeckillVoucher seckill = seckillMap.get(voucherId);
            if (voucher == null || seckill == null) {//两张表都命中才继续
                continue;
            }
            VoucherRecommendVO vo = new VoucherRecommendVO();// 新建一个空的 VO
            vo.setVoucherId(voucher.getId());//券 ID ← 从券对象取
            vo.setShopId(voucher.getShopId());//店铺 ID
            vo.setTitle(voucher.getTitle());//标题
            vo.setPayValue(voucher.getPayValue());//购买价 ← 券表
            vo.setActualValue(voucher.getActualValue());//抵扣金额 ← 券表
            vo.setBeginTime(seckill.getBeginTime());//生效时间 ← 秒杀表
            vo.setEndTime(seckill.getEndTime());//失效时间 ← 秒杀表
            vo.setStock(seckill.getStock());//库存 ← 秒杀表
            vo.setPriority(priorityMap.getOrDefault(voucherId, 0));//优先级 ← 场景表，默认0
            // Day11：优惠比例 + 可解释推荐理由（纯规则生成）
            vo.setDiscountRatio(computeDiscountRatio(voucher));// 优惠比例（折扣力度）越小越划算
            vo.setReasonCodes(buildReasonCodes(sceneCode, voucher, budgetFen));// 推荐理由码（程序/前端逻辑用）
            vo.setReason(buildReasonText(sceneCode, voucher, budgetFen));// 推荐理由（可读）（话）—— 给【真实用户】看
            voList.add(vo);
        }

        // Day11 顺序调整：先全量确定受控候选集的排序，再分页（避免每页局部排序）
        sortByRules(voList);

        // 8. 分页（内存分页，数据量小）
        int page = query.getPage();
        int pageSize = query.getPageSize();
        long total = voList.size();
        int fromIndex = (page - 1) * pageSize;
        int toIndex = Math.min(fromIndex + pageSize, voList.size());
        if (fromIndex >= voList.size()) {
            return Result.ok(Collections.emptyList(), total);
        }
        List<VoucherRecommendVO> pageList = voList.subList(fromIndex, toIndex);

        return Result.ok(pageList, total);
    }

    /**
     * 参数校验：场景白名单、预算为正、页码为正、页大小不超过上限
     *
     * @return null 表示校验通过，否则返回失败的 Result
     */
    private Result validate(RecommendQuery query) {
        if (query == null) {
            return Result.fail("请求参数不能为空");
        }
        String scene = query.getScene();
        if (scene == null || scene.trim().isEmpty()) {
            return Result.fail("场景参数 scene 不能为空");
        }
        if (normalizeScene(scene) == null) {
            return Result.fail("未知场景：" + scene + "，仅支持 jucan/yuehui/diyusuan（或 dinner/date/lowbudget）");
        }
        Integer budget = query.getBudget();
        if (budget == null || budget <= 0) {
            return Result.fail("预算 budget 必须为正数（单位：元）");
        }
        Integer page = query.getPage();
        if (page == null || page < 1) {
            return Result.fail("页码 page 必须大于等于 1");
        }
        Integer pageSize = query.getPageSize();
        if (pageSize == null || pageSize < 1) {
            return Result.fail("页大小 pageSize 必须大于等于 1");
        }
        if (pageSize > MAX_PAGE_SIZE) {
            return Result.fail("页大小 pageSize 不能超过 " + MAX_PAGE_SIZE);
        }
        return null;
    }

    /**
     * 场景编码标准化：别名 -> 标准编码
     *
     * @return 标准场景编码，不在白名单返回 null
     */
    private String normalizeScene(String scene) {
        if (scene == null) {
            return null;
        }
        String lower = scene.trim().toLowerCase();//toLowerCase() → 全转小写   trim去掉字符串首尾的空白字符（空格、制表符 \t、换行 \n 等）
        if (SCENE_WHITELIST.containsKey(lower)) {
            return lower;
        }
        //查别名映射key 存在 → 返回对应的 value key 不存在 → 返回 null
        return SCENE_ALIAS.get(lower);
    }

    /**
     * 计算优惠比例（折扣力度）= payValue / actualValue，单位同为“分”，越接近 0 折扣越大。
     * 限制异常分母：actualValue <= 0 时无法算出真实折扣，返回 Double.MAX_VALUE 兜底排最后。
     * 注意：不把 actualValue（抵扣金额）直接当作“实际节省金额”——节省 = actualValue - payValue。
     */
    private double computeDiscountRatio(Voucher voucher) {
        Long actual = voucher.getActualValue();
        Long pay = voucher.getPayValue();
        if (actual == null || actual <= 0L || pay == null) {
            return Double.MAX_VALUE;
        }
        return (double) pay / actual;
    }

    /**
     * 规则编码集合：每条理由都能对应到真实字段与规则，不虚构销量/评分/画像。
     * - SCENE_MATCH    符合当前查询场景（@param sceneCode）
     * - BUDGET_OK      买券价格 payValue <= 预算 budgetFen（单位分）
     * - SAVING_AMOUNT  实际节省 = actualValue - payValue 为正（有真实折扣空间时）
     */
    //码）—— 给【程序/前端逻辑】用
    private List<String> buildReasonCodes(String sceneCode, Voucher voucher, long budgetFen) {
        List<String> codes = new ArrayList<>();
        codes.add("SCENE_MATCH");
        if (voucher.getPayValue() != null && voucher.getPayValue() <= budgetFen) {
            codes.add("BUDGET_OK");
        }
        Long saving = savingFen(voucher);
        if (saving != null && saving > 0) {
            codes.add("SAVING_AMOUNT");
        }
        return codes;
    }

    /**
     * 生成可读的推荐理由文本（由规则拼接，不调用大模型）
     */
    //（话）—— 给【真实用户】看
    private String buildReasonText(String sceneCode, Voucher voucher, long budgetFen) {
        List<String> parts = new ArrayList<>();
        parts.add("符合" + sceneDisplayName(sceneCode) + "场景");
        if (voucher.getPayValue() != null && voucher.getPayValue() <= budgetFen) {
            parts.add("买券价格在预算内");
        }
        Long saving = savingFen(voucher);
        if (saving != null && saving > 0) {
            parts.add("最多可省" + (saving / 100L) + "元");
        }
        return String.join("；", parts);
    }

    /**
     * 实际节省金额（分）= actualValue - payValue；任一为空或为负则视为 0 节省。
     * 明确：抵扣金额 ≠ 节省金额，必须扣掉自己的购买成本。
     */
    //算出这张券买了之后用户真正能省多少钱
    private Long savingFen(Voucher voucher) {
        Long actual = voucher.getActualValue();
        Long pay = voucher.getPayValue();
        if (actual == null || pay == null || actual - pay <= 0) {
            return null;
        }
        return actual - pay;// 真正省下的钱（单位：分）
    }

    /**
     * 读取场景候选集：优先从 Redis 缓存读（key=recommend:scene:{scene}:v1，只含券ID+优先级），
     * 未命中则查库并回写缓存。预算/时间/库存过滤不在此完成，仍实时查询，因此换预算不产生新 key。
     * TTL 短且带随机偏移，给下架/配置变更的可见延迟一个明确上界。
     * Redis 不可用时降级查库，返回业务正常结果。
     *
     * @param sceneCode 标准场景编码
     * @return 已启用、按优先级升序的候选券（券ID + 优先级），无候选或缓存为空时返回空列表
     */
    private List<SceneCacheItem> loadSceneCandidates(String sceneCode) {
        String key = RECOMMEND_SCENE_KEY + sceneCode + RECOMMEND_SCENE_VERSION;
        // a) 先读缓存
        try {
            String json = stringRedisTemplate.opsForValue().get(key);
            if (StrUtil.isNotBlank(json)) {
                return JSONUtil.toList(json, SceneCacheItem.class);//显式把类的 .class 传进去，让 Hutool 的 JSON 库“知道该按哪个类的字段来组装对象”
            }
            // 命中空值缓存（"[]"或空字符串）也直接返回空，防缓存穿透
            if (json != null) {
                return Collections.emptyList();
            }
        } catch (Exception e) {
            log.warn("[recommend-cache] 读取候选集缓存失败，降级查库 key={}, err={}", key, e.getMessage());
        }

        // b) 缓存未命中（或 Redis 不可用）→ 查库：启用 + 场景 + 优先级升序
        //这句是在做**「类型转换 + 字段瘦身」**：把数据库查出来的 List<VoucherScene> 转成 List<SceneCacheItem>
        List<VoucherScene> scenes = list(new LambdaQueryWrapper<VoucherScene>()
                .eq(VoucherScene::getSceneCode, sceneCode)
                .eq(VoucherScene::getEnabled, true)
                .orderByAsc(VoucherScene::getPriority));

        if (scenes == null || scenes.isEmpty()) {
            // 空候选也写空值缓存，防止穿透
            tryWriteCache(key, Collections.emptyList(), RECOMMEND_SCENE_NULL_TTL);
            return Collections.emptyList();
        }

        List<SceneCacheItem> candidates = scenes.stream()
                //对每个元素做转换：把每个 VoucherScene 变成 SceneCacheItem
                //即：从 VoucherScene 里只取出 voucherId 和 priority 两个字段，塞进一个新的 SceneCacheItem
                .map(s -> new SceneCacheItem(s.getVoucherId(), s.getPriority()))
                .collect(Collectors.toList());

        // 短 TTL + 随机偏移（0~15s），错开集中失效
        tryWriteCache(key, candidates, RECOMMEND_SCENE_TTL);
        return candidates;
    }

    /**
     * 写候选集缓存；TTL 加 0~15s 随机偏移并留出空值缓存分支。失败仅记录日志，不阻断业务。
     */     //  要写入的 Redis key（如 recommend:scene:jucan:v1           要缓存的候选集
    private void tryWriteCache(           String key,    List<SceneCacheItem> items  , Long baseTtlSeconds) {
        try {
            long ttl = baseTtlSeconds + ThreadLocalRandom.current().nextLong(0, 16L);//在当前线程里生一个 0~15 的随机长整数
            //List<SceneCacheItem> 序列化成 JSON 字符串（写入格式）。
            //写入 key，指定值、过期数值、过期单位。
            stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(items), ttl, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("[recommend-cache] 写候选集缓存失败 key={}, err={}", key, e.getMessage());
        }
    }

    /**
     * 固定排序规则（全量排序后再分页，保证跨页顺序稳定不重复）：
     * 1) 场景配置优先级 priority 升序（数值越小越靠前）
     * 2) 优惠比例 discountRatio 升序（折扣越大越靠前）
     * 3) 券ID 升序（作为稳定性的最终决策键，同分时顺序可复现）
     */
    //：按"优先级 → 折扣 → 券ID"三级规则，给券列表排一个固定的先后顺序
    private void sortByRules(List<VoucherRecommendVO> list) {
        list.sort(java.util.Comparator//是 Java 里给 List 排序的方法，参数是一个 Comparator（比较器
                .comparingInt(VoucherRecommendVO::getPriority)
                .thenComparingDouble(VoucherRecommendVO::getDiscountRatio)
                .thenComparingLong(VoucherRecommendVO::getVoucherId));
    }

    /**
     * 场景编码 -> 展示名称（供推荐理由使用）
     */
    private String sceneDisplayName(String sceneCode) {
        return SCENE_WHITELIST.getOrDefault(sceneCode, sceneCode);
    }
}
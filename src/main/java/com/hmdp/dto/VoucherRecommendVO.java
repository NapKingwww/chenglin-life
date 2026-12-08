package com.hmdp.dto;

import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 优惠券场景推荐返回视图对象
 * 库存展示只能作参考，购买必须走秒杀链路重校验
 *
 * @author hmdp
 * @since 2026-10-29
 */
@Data
public class VoucherRecommendVO implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 优惠券ID
     */
    private Long voucherId;

    /**
     * 店铺ID
     */
    private Long shopId;

    /**
     * 代金券标题
     */
    private String title;

    /**
     * 购买价（支付金额），单位：分
     */
    private Long payValue;

    /**
     * 抵扣金额，单位：分
     */
    private Long actualValue;

    /**
     * 秒杀活动开始时间
     */
    private LocalDateTime beginTime;

    /**
     * 秒杀活动结束时间
     */
    private LocalDateTime endTime;

    /**
     * 库存（仅作参考，实际以秒杀链路校验为准）
     */
    private Integer stock;

    /**
     * 同场景下的推荐优先级
     */
    private Integer priority;

    /**
     * 优惠比例（折扣力度）= payValue / actualValue，越小越划算；
     * actualValue <= 0（无真实折扣的异常分母）时为 Double.MAX_VALUE 兜底排最后
     */
    private Double discountRatio;

    /**
     * 命中的推荐规则编码集合：SCENE_MATCH / BUDGET_OK / SAVING_AMOUNT
     * 由业务规则生成，不调用大模型、不虚构销量/评分/画像
     */
    private List<String> reasonCodes;

    /**
     * 规则生成的推荐理由文本（如“符合聚餐场景；买券价格在预算内；预计可节省1.0元”）
     */
    private String reason;
}
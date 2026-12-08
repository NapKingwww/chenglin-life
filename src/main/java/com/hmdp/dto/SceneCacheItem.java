package com.hmdp.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 推荐候选集缓存条目：只缓存"场景 -> 券ID + 优先级"，不含预算与分页。
 * 预算/时间/库存的过滤仍实时查询，因此换预算、分页不会产生新缓存 key。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class SceneCacheItem implements Serializable {

    /**
     * 优惠券ID
     */
    private Long voucherId;

    /**
     * 场景优先级，数值越小越靠前
     */
    private Integer priority;
}
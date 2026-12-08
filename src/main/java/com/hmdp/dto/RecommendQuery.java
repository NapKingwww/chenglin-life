package com.hmdp.dto;

import lombok.Data;

import java.io.Serializable;

/**
 * 优惠券场景推荐查询参数
 *
 * @author hmdp
 * @since 2026-10-29
 */
@Data
public class RecommendQuery implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 消费场景编码：jucan-聚餐、yuehui-约会、diyusuan-低预算（也支持 dinner/date/lowbudget 别名）
     */
    private String scene;

    /**
     * 买券预算，单位：元，必须为正数
     */
    private Integer budget;

    /**
     * 页码，从 1 开始，默认 1
     */
    private Integer page = 1;

    /**
     * 每页大小，默认 10，最大 100
     */
    private Integer pageSize = 10;
}
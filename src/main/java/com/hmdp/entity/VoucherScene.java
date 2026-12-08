package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * <p>
 * 优惠券-消费场景 映射表，由维护者配置券所属场景与推荐优先级
 * </p>
 *
 * @author hmdp
 * @since 2026-10-28
 */
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("tb_voucher_scene")
public class VoucherScene implements Serializable {

    private static final long serialVersionUID = 1L;

    /**
     * 主键
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 优惠券id，逻辑关联 tb_voucher.id（不建物理外键，沿用工程风格）
     */
    private Long voucherId;

    /**
     * 消费场景编码：jucan-聚餐、yuehui-约会、diyusuan-低预算
     */
    private String sceneCode;

    /**
     * 推荐优先级，数值越小越靠前
     */
    private Integer priority;

    /**
     * 是否启用：true-启用，false-停用（停用的映射不参与推荐）
     */
    private Boolean enabled;

    /**
     * 更新时间，由数据库 ON UPDATE CURRENT_TIMESTAMP 维护
     */
    private LocalDateTime updateTime;
}
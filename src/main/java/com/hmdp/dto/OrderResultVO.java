package com.hmdp.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 异步抢券处理结果查询 VO
 * <p>status 取值：PROCESSING / CREATED / RETRYING</p>
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class OrderResultVO implements Serializable {
    private static final long serialVersionUID = 1L;

    private Long orderId;
    private String status;
}
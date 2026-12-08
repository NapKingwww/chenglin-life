package com.hmdp.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.hmdp.dto.Result;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.VoucherOrder;

/**
 * <p>
 *  服务类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
public interface IVoucherOrderService extends IService<VoucherOrder> {

    Result seckillVoucher(Long voucherId);
    void createVoucherOrder(VoucherOrder voucherOrder);

    /**
     * 查询异步抢券订单处理结果（PROCESSING / CREATED / RETRYING）
     *
     * @param orderId 订单号
     * @return 处理结果（含订单ID与状态），越权或未找到时返回 fail
     */
    Result queryOrderResult(Long orderId);
}
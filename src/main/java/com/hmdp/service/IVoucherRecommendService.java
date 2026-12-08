package com.hmdp.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.hmdp.dto.RecommendQuery;
import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherScene;

/**
 * 优惠券场景推荐 服务类
 *
 * @author hmdp
 * @since 2026-10-29
 */
public interface IVoucherRecommendService extends IService<VoucherScene> {

    /**
     * 按场景和预算推荐正在进行的秒杀券
     *
     * @param query 查询参数（scene、budget、page、pageSize）
     * @return 推荐结果（分页），无匹配时返回空列表
     */
    Result recommend(RecommendQuery query);
}
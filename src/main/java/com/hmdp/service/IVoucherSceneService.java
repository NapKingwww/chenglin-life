package com.hmdp.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.hmdp.entity.VoucherScene;

/**
 * <p>
 * 优惠券-消费场景映射 服务类
 * </p>
 *
 * @author hmdp
 * @since 2026-10-28
 */
public interface IVoucherSceneService extends IService<VoucherScene> {

    /**
     * 更新数据库后使指定场景的推荐候选集缓存失效（删除缓存 key）。
     * 供后台维护路径调用，不对外暴露无鉴权的配置接口。
     *
     * @param sceneCode 场景编码（jucan/yuehui/diyusuan）
     */
    //配置表服务：维护 tb_voucher_scene（某场景该含哪些券）
    void clearRecommendCache(String sceneCode);
}
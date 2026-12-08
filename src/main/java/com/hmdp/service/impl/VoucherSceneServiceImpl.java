package com.hmdp.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.entity.VoucherScene;
import com.hmdp.mapper.VoucherSceneMapper;
import com.hmdp.service.IVoucherSceneService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;

import static com.hmdp.utils.RedisConstants.RECOMMEND_SCENE_KEY;
import static com.hmdp.utils.RedisConstants.RECOMMEND_SCENE_VERSION;

/**
 * <p>
 * 优惠券-消费场景映射 服务实现类
 * </p>
 *
 * @author hmdp
 * @since 2026-10-28
 */
@Slf4j
@Service
public class VoucherSceneServiceImpl extends ServiceImpl<VoucherSceneMapper, VoucherScene> implements IVoucherSceneService {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Override
    public void clearRecommendCache(String sceneCode) {
        if (StrUtil.isBlank(sceneCode)) {//StrUtil.isBlank(...)：Hutool 工具，判断字符串是不是「空白的。空白”包括三种：null、空串 ""、纯空格 " "
            return;
        }
        String key = RECOMMEND_SCENE_KEY + sceneCode + RECOMMEND_SCENE_VERSION;
        try {
            stringRedisTemplate.delete(key);
            log.info("[recommend-cache] 已删除场景缓存 key = {}", key);
        } catch (Exception e) {
            log.warn("[recommend-cache] 删除缓存失败 key = {}, err = {}", key, e.getMessage());
        }
    }
}
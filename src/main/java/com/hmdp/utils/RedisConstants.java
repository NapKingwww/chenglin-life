package com.hmdp.utils;

public class RedisConstants {
    public static final String LOGIN_CODE_KEY = "login:code:";
    public static final Long LOGIN_CODE_TTL = 2L;
    public static final String LOGIN_USER_KEY = "login:token:";
    public static final Long LOGIN_USER_TTL = 36000L;

    public static final Long CACHE_NULL_TTL = 2L;

    public static final Long CACHE_SHOP_TTL = 30L;
    public static final String CACHE_SHOP_KEY = "cache:shop:";
    public static final Long CACHE_SHOP_TYPE_TTL = 30L;
    public static final String CACHE_SHOP_TYPE_KEY = "cache:shopType:";

    public static final String LOCK_KEY_PREFIX = "lock:";
    public static final String LOCK_SHOP_KEY = "lock:shop:";
    public static final Long LOCK_SHOP_TTL = 10L;

    public static final String SECKILL_STOCK_KEY = "seckill:stock:";
    public static final String BLOG_LIKED_KEY = "blog:liked:";
    public static final String FEED_KEY = "feed:";
    public static final String SHOP_GEO_KEY = "shop:geo:";
    public static final String USER_SIGN_KEY = "sign:";

    /** 推荐候选集缓存：recommend:scene:{scene}:{version}，只缓存"券ID + 优先级"，不含预算/分页 */
    public static final String RECOMMEND_SCENE_KEY = "recommend:scene:";
    public static final String RECOMMEND_SCENE_VERSION = ":v1";
    /** 推荐候选集 TTL（秒），短 TTL + 随机偏移，给下架/配置变更的可见性明确上界 */
    public static final Long RECOMMEND_SCENE_TTL = 60L;
    /** 推荐空候选缓存 TTL（秒），防缓存穿透 */
    public static final Long RECOMMEND_SCENE_NULL_TTL = 30L;

    /** 异步订单处理结果（短时记录）：value 为 JSON {userId,status} */
    public static final String SECKILL_ORDER_RESULT_KEY = "seckill:result:";
    public static final Long SECKILL_ORDER_RESULT_TTL = 300L;
    /** 订单处理状态 */
    public static final String ORDER_STATUS_PROCESSING = "PROCESSING";//处理中
    public static final String ORDER_STATUS_CREATED = "CREATED";//已创建
    public static final String ORDER_STATUS_RETRYING = "RETRYING";//重试中
}
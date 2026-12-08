package com.hmdp.utils;

import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.hmdp.entity.Shop;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.LocalDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;


import static com.hmdp.utils.RedisConstants.*;

@Slf4j
@Configuration
public class CacheClient {
    private final StringRedisTemplate stringRedisTemplate;
    public CacheClient(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }
    public  void set(String key, Object value,Long time, TimeUnit unit){

        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(value), time, unit);

    }
    public  void setWithLogicalExpire(String key, Object value,Long time, TimeUnit unit){
        RedisData redisData= new RedisData();
        redisData.setData(value);
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(unit.toSeconds(time)));
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(redisData));

    }
    public <R,ID> R queryWithPassThrough(String keyPrefix, ID id, Class<R> type, Function<ID,R>dbFallback,Long time, TimeUnit unit){
        String key=keyPrefix + id;
        // 从缓存中查询
        String json= stringRedisTemplate.opsForValue().get(key);
        //判断是否存在
        if(StrUtil.isNotBlank(json)){
            //存在直接返回
            return JSONUtil.toBean(json, type);
        }

        //判断命中是否为空值
        if(json!=null){
            return null;
        }
        //不存在从数据库查询
        R r= dbFallback.apply(id);
        if(r == null){
            stringRedisTemplate.opsForValue().set(key, "", CACHE_NULL_TTL, TimeUnit.MINUTES);
            return null;
        }

        //数据库存在，写入缓存
        this.set(key,r,time,unit);
        //返回结果
        return r;
    }

    private  static  final ExecutorService CACHE_REBUILD_EXECUTOR= Executors.newFixedThreadPool(10);

    //[修饰符]<类型参数列表>返回类型   方法名(参数列表)
    public  <R,ID>    R  queryWithLogicalExpire(String keyPrefix, ID id,Class<R> type,Function<ID,R>dbFallback,Long time, TimeUnit unit){
        String key=keyPrefix + id;
        String json= stringRedisTemplate.opsForValue().get(key);
        //1.未命中缓存：缓存从没预热过，直接查库+预热
        if(StrUtil.isBlank(json)){
            R r= dbFallback.apply(id);
            if(r == null){
                return null;
            }
            this.setWithLogicalExpire(key, r, time, unit);
            return r;
        }

        //2.命中，反序列化
        RedisData redisData= JSONUtil.toBean(json,RedisData.class);
        JSONObject data =(JSONObject)redisData.getData();
        R r= JSONUtil.toBean(data, type);
        LocalDateTime expireTime= redisData.getExpireTime();

        //3.未过期，直接返回
        if(expireTime.isAfter(LocalDateTime.now())){
            return r;
        }

        //4.已过期，缓存重建
        String lockKey=LOCK_KEY_PREFIX + keyPrefix + id;
        boolean isLock=tryLock(lockKey);

        if(isLock) {
            CACHE_REBUILD_EXECUTOR.submit(()->{
                try {
                    R newR = dbFallback.apply(id);
                    if(newR != null){
                        this.setWithLogicalExpire(key, newR, time, unit);
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                } finally {
                    unLock(lockKey);
                }
            });
        }

        //返回旧数据（无论有没有拿到锁，都返回过期数据保证可用）
        return r;
    }
    private boolean tryLock(String key){
        boolean flag= stringRedisTemplate.opsForValue().setIfAbsent(key,"1",10,TimeUnit.SECONDS);
        return BooleanUtil.isTrue(flag);

    }

    private  void unLock(String key){
        stringRedisTemplate.delete(key);
    }





}
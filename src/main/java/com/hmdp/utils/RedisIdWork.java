package com.hmdp.utils;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import javax.annotation.Resource;

@Component
public class RedisIdWork {

    private  static  final long START_TIMESTAMP = 1672531200L;
    private  static  final int COUNT_BTIS=32;
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    public  long nextId(String keyPrefix) {
        // 1. 生成时间戳
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        long nowSecond = now.toEpochSecond(ZoneOffset.UTC);
        long timestamp = nowSecond - START_TIMESTAMP;

        // 2. 生成序列号
        //2.1获取当前日期，精确到天
        String date = now.format(DateTimeFormatter.ofPattern("yyyy:MM:dd"));
        long count = stringRedisTemplate.opsForValue().increment("icr:" + keyPrefix+":"+date);
        // 3. 拼接B并返回
        return  timestamp<<COUNT_BTIS|count;

    }

    public  static  void  main(String[] args) {
        LocalDateTime localDateTime = LocalDateTime.of(2022, 1, 1, 0, 0, 0);
        long Second = localDateTime.toEpochSecond(ZoneOffset.UTC);
        System.out.println(Second);
    }
}

package com.hmdp;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import javax.annotation.Resource;
import java.time.Duration;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest
public class RedisLockMisDeleteTest {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT;

    static {
        UNLOCK_SCRIPT = new DefaultRedisScript<>();
        UNLOCK_SCRIPT.setScriptText(
                "if redis.call('get', KEYS[1]) == ARGV[1] then " +
                        "return redis.call('del', KEYS[1]) " +
                        "else " +
                        "return 0 " +
                        "end"
        );
        UNLOCK_SCRIPT.setResultType(Long.class);
    }

    @Test
    public void testLockMisDelete() throws InterruptedException {
        String lockKey = "test:lock:misdelete";
        String ownerA = "thread-A";
        String ownerB = "thread-B";

        System.out.println("========== 锁误删模拟测试 ==========");
        System.out.println("");

        stringRedisTemplate.delete(lockKey);

        System.out.println("Step 1: 线程A 加锁，过期时间 2 秒");
        Boolean locked = stringRedisTemplate.opsForValue()
                .setIfAbsent(lockKey, ownerA, Duration.ofSeconds(2));
        System.out.println("  线程A 加锁结果: " + locked);
        assertEquals(true, locked, "线程A 应该加锁成功");

        System.out.println("");
        System.out.println("Step 2: 等待 3 秒，线程A 的锁过期...");
        Thread.sleep(3000);

        String lockAfterExpire = stringRedisTemplate.opsForValue().get(lockKey);
        System.out.println("  锁过期后 key 的值: " + lockAfterExpire);
        assertEquals(null, lockAfterExpire, "锁过期后 key 应该不存在");

        System.out.println("");
        System.out.println("Step 3: 线程B 抢到了锁");
        Boolean lockedB = stringRedisTemplate.opsForValue()
                .setIfAbsent(lockKey, ownerB, Duration.ofSeconds(30));
        System.out.println("  线程B 加锁结果: " + lockedB);
        assertEquals(true, lockedB, "线程B 应该加锁成功");

        String currentOwner = stringRedisTemplate.opsForValue().get(lockKey);
        System.out.println("  当前锁的持有者: " + currentOwner);
        assertEquals(ownerB, currentOwner, "当前持有者应该是线程B");

        System.out.println("");
        System.out.println("Step 4: 线程A 用 Lua 脚本尝试解锁（此时锁是 B 的）");
        Long result = stringRedisTemplate.execute(
                UNLOCK_SCRIPT,
                Collections.singletonList(lockKey),
                ownerA
        );
        System.out.println("  Lua 脚本返回: " + result + " (0=未删除, 1=删除了)");
        assertEquals(0L, result, "owner 不匹配，Lua 脚本应该返回 0，不能删除");

        System.out.println("");
        System.out.println("Step 5: 验证线程B 的锁还在");
        String afterUnlock = stringRedisTemplate.opsForValue().get(lockKey);
        System.out.println("  解锁尝试后锁的值: " + afterUnlock);
        assertNotNull(afterUnlock, "线程B 的锁不应该被删除！");
        assertEquals(ownerB, afterUnlock, "锁的持有者应该仍然是线程B");

        System.out.println("");
        System.out.println("Step 6: 验证直接用 DEL 命令会误删（对比实验）");
        stringRedisTemplate.delete(lockKey);
        stringRedisTemplate.opsForValue().set(lockKey, ownerB, Duration.ofSeconds(30));
        System.out.println("  线程B 重新加锁");
        stringRedisTemplate.delete(lockKey);
        String deletedCheck = stringRedisTemplate.opsForValue().get(lockKey);
        System.out.println("  直接 DEL 后锁的值: " + deletedCheck);
        assertEquals(null, deletedCheck, "直接用 DEL 无论 owner 是谁都会删除，这就是误删！");

        System.out.println("");
        System.out.println("========== 结论 ==========");
        System.out.println("Lua 脚本原子判断 owner -> 不会误删别人的锁");
        System.out.println("直接 DEL -> 无条件删除，会出现误删");

        stringRedisTemplate.delete(lockKey);
    }

    @Test
    public void testLockMisDeleteConcurrent() throws InterruptedException {
        String lockKey = "test:lock:concurrent";
        String ownerA = "owner-A";
        String ownerB = "owner-B";

        System.out.println("========== 并发锁误删模拟 ==========");
        System.out.println("");

        stringRedisTemplate.delete(lockKey);

        Thread threadA = new Thread(() -> {
            try {
                System.out.println("[线程A] 加锁，2秒过期");
                stringRedisTemplate.opsForValue()
                        .setIfAbsent(lockKey, ownerA, Duration.ofSeconds(2));
                System.out.println("[线程A] 加锁成功，模拟执行业务...");

                Thread.sleep(4000);

                System.out.println("[线程A] 业务完成，尝试解锁（但锁可能已被 B 抢走）");
                Long result = stringRedisTemplate.execute(
                        UNLOCK_SCRIPT,
                        Collections.singletonList(lockKey),
                        ownerA
                );
                System.out.println("[线程A] Lua 解锁结果: " + result + " (0=失败, 1=成功)");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "Thread-A");

        Thread threadB = new Thread(() -> {
            try {
                Thread.sleep(3500);

                System.out.println("[线程B] 尝试加锁...");
                Boolean locked = stringRedisTemplate.opsForValue()
                        .setIfAbsent(lockKey, ownerB, Duration.ofSeconds(30));
                System.out.println("[线程B] 加锁结果: " + locked);

                Thread.sleep(2000);
                String owner = stringRedisTemplate.opsForValue().get(lockKey);
                System.out.println("[线程B] 当前锁的持有者: " + owner);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "Thread-B");

        threadA.start();
        Thread.sleep(500);
        threadB.start();

        threadA.join(15000);
        threadB.join(15000);

        String finalOwner = stringRedisTemplate.opsForValue().get(lockKey);
        System.out.println("");
        System.out.println("最终锁的持有者: " + finalOwner);
        System.out.println("========== 完成 ==========");

        stringRedisTemplate.delete(lockKey);
    }
}
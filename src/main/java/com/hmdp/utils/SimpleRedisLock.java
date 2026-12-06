package com.hmdp.utils;

// ═══════════════════════════════════════════════════════════════════
// SimpleRedisLock（简易分布式锁）—— 手写版分布式锁的教学实现。
// 原理：SETNX + TTL 抢锁（原子命令，不存在才写入），释放时用 Lua 脚本
// "先比对锁里的线程标识，一致才 DEL" —— 防止线程 A 业务超时锁过期后，线程 B 拿到新锁，而 A 醒来误删了 B 的锁。
// 两个防误删设计：
//   ① ID_PREFIX：类加载时生成的 JVM 级 UUID——多实例部署时区分"是哪个进程的线程"；
//   ② Thread.currentThread().getId()：同一实例内区分"是哪个线程"。
// 局限（面试可讲）：不可重入、无看门狗自动续期（业务超过 TTL 会并发持锁）——
// 生产方案见 Redisson（本项目已配置 RedissonClient 但未启用其锁，可作改造练习）。
// 使用方：原版秒杀方案（一对一单互斥）；当前版本秒杀已改走 Lua+MQ，本类保留作原理参考。
// ═══════════════════════════════════════════════════════════════════
import cn.hutool.core.lang.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.Collections;
import java.util.concurrent.TimeUnit;

public class SimpleRedisLock implements ILock {

    // 锁的业务名：不同业务用不同锁名隔离（如 order、shop），互不阻塞
    private String name;

    // Redis 客户端：抢锁/释放全经它
    private StringRedisTemplate stringRedisTemplate;

    // 锁 key 统一前缀：lock{name}
    private static final String KEY_PREFIX = "lock";

    // JVM 级线程标识前缀：UUID 在类加载时生成且整个进程唯一——
    // 集群部署时 A 机器的线程永远不会误删 B 机器持有的锁（防跨实例误删）
    private static final String ID_PREFIX = UUID.randomUUID().toString(true) + "-";

    /**
     * 脚本初始化：在程序启动时，先创建一个“Lua 脚本执行器”，并告诉它三件事：脚本文件在哪、执行后返回的值按什么 Java
     * 类型接收，它本身不做任何业务，只是“准备工作”。真正执行要到 delLock() 被调用时才发生
     */
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT;
    static {
        UNLOCK_SCRIPT = new DefaultRedisScript<>();
        UNLOCK_SCRIPT.setLocation(new ClassPathResource("unlock.lua"));
        UNLOCK_SCRIPT.setResultType(Long.class);
    }

    // SimpleRedisLock（构造器）：锁名与 Redis 客户端由调用方传入（本类非 Spring Bean）
    public SimpleRedisLock(String name, StringRedisTemplate stringRedisTemplate) {
        this.name = name;
        this.stringRedisTemplate = stringRedisTemplate;
    }

    // tryLock（尝试获取锁）：SETNX+TTL 一步完成——成功=锁到手；失败=锁被别人持有，不等待直接返回 false
    @Override
    public boolean tryLock(long timeoutSec) {

        // 获取线程完整标识 = JVM UUID + 线程 ID：全局唯一，是释放时"验明正身"的凭证
        String threadId = ID_PREFIX + Thread.currentThread().getId();

        // "抢锁+上保险丝（TTL）"一次完成：SET key value NX EX timeoutSec：原子命令，，
        // 持锁线程即使崩溃，锁也会在 TTL 后自动消失，不会永久死锁
        Boolean success = stringRedisTemplate.opsForValue()
                .setIfAbsent(KEY_PREFIX + name, threadId, timeoutSec, TimeUnit.SECONDS);

        // hutool 式判真：Boolean 可能是 null（管道/事务返回），安全转 boolean
        return Boolean.TRUE.equals(success);
    }

    // delLock（释放锁）：调 Lua 脚本"比对标识一致才删"——判断与删除在 Redis 端原子执行
    @Override
    public void delLock() {

        // KEYS[1]=锁 key；ARGV[1]=当前线程完整标识：脚本内部 GET 比对一致才 DEL，
        // 只会删掉"自己加的锁"，绝不误伤后来者
        stringRedisTemplate.execute(
                UNLOCK_SCRIPT,
                Collections.singletonList(KEY_PREFIX + name),
                ID_PREFIX + Thread.currentThread().getId());
    }
}

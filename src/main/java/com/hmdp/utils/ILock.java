package com.hmdp.utils;

// ═══════════════════════════════════════════════════════════════════
// ILock（分布式锁契约）—— 锁的"岗位说明书"：只有 tryLock/delLock 两个动作。
// 实现者 SimpleRedisLock（手写教学版）；对照演进：Redisson 的 RLock
// 同样满足"尝试获取/释放"语义但多了可重入与看门狗——接口不变，实现升级。
// [语义注] tryLock 是"非阻塞尝试"：抢不到立刻返回 false，不自旋不排队——
// 秒杀场景宁可快速失败也不让线程堆积。
// ═══════════════════════════════════════════════════════════════════
public interface ILock {
    
    /**
     * 尝试获取锁
     * @param timeoutSec 锁的自动过期时间（秒）：持锁线程崩溃后的"保险丝"
     * @return true=抢到锁；false=锁被他人持有（不等待）
     */
    boolean tryLock(long timeoutSec);

    /**
     * 释放锁
     */
    // delLock（释放）：实现必须保证"只释放自己持有的锁"（Lua 比对标识后删除）
    void delLock();
}

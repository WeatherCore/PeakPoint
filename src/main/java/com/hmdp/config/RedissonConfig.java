package com.hmdp.config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// ═══════════════════════════════════════════════════════════════════
// RedissonConfig（Redisson 客户端配置）—— 生产级分布式锁的"备胎库"。
// Redisson 提供可重入锁、看门狗自动续期、读写锁、RedLock 等，与项目中已有的 StringRedisTemplate 属于同类工具。既然已有 StringRedisTemplate，为什么还要引入它？关键在于它能提供 StringRedisTemplate 做不到的能力
// 本项目当前秒杀走 Lua+MQ 方案未实际使用它，保留声明作为演进对照（面试可讲：手写锁暴露原理 → Redisson 补齐生产能力）
// [连接细节] Redisson 不读 application.yaml 的 spring.redis 配置，地址独立声明。
// ═══════════════════════════════════════════════════════════════════
@Configuration
public class RedissonConfig {

    // redissonClient（Redisson 客户端单例）：注入容器后可 @Resource 注入使用（不过本项目暂无使用方）
    // [对照学习] 生产分布式锁入口：redissonClient.getLock(name) 即得可重入+自动续期锁
    // [为什么配它] Redisson 底层是 Netty：连接复用、命令异步流水线，性能优于裸 Lettuce 场景下的手写封装
    @Bean
    public RedissonClient redissonClient() {

        // Redisson 的 Config 与 Spring 的 Redis 配置相互独立：地址要在这里再写一遍
        Config config = new Config();
        // 单机模式：连接本机 Redis——集群部署时换 useClusterServers()
        config.useSingleServer()
                .setAddress("redis://127.0.0.1:6379") // 注意协议前缀 redis:// 不能省
                .setConnectionPoolSize(4) // 连接池上限 4：教学项目从简，生产按并发调大
                .setConnectionMinimumIdleSize(1); // 最小空闲连接 1：保底一条随时可用

        // 使用 Netty 的堆内存分配，避免直接内存不足
        // 堆内存分配：容器/小内存机器上 direct memory 可能不足，改用堆分配规避 OOM
        config.setNettyThreads(2);

        // 按配置创建客户端并交给 Spring 容器管理生命周期
        return Redisson.create(config);
    }
}

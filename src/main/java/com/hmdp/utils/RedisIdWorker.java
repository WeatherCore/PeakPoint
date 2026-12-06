package com.hmdp.utils;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

// ═══════════════════════════════════════════════════════════════════
// RedisIdWorker（全局唯一 ID 生成器）—— 秒杀订单号的出生地。
// 结构：符号位(1) + 时间戳(31位) + 序列号(32位)，64 位正好塞进一个 Long。
//   时间戳：当前秒 - 2022-01-01 起点秒（1640995200），可用约 69 年；
//   序列号：Redis INCR 自增，按"天"分 key（icr:order:yyyy:MM:dd）——
//           单 key 每天最多 2^32 个，防溢出；副产品是天然按天统计订单量。
// 为什么不用数据库自增？自增 ID 会泄露销量规律、分布式下多实例冲突。
// 为什么不用 UUID？无序导致 B+ 树页分裂，索引性能差。
// 使用方：VoucherOrderServiceImpl#seckillVoucher（生成 orderId）。
// ═══════════════════════════════════════════════════════════════════
@Component
public class RedisIdWorker {

    // 开始时间戳
    // 2022-01-01 00:00:00 的秒级时间戳：时间戳起点定在这里，31 位能用到 2091 年
    private static final long BEGIN_TIMESTAMP=1640995200L;

    // 序列号位数
    // 序列号占低 32 位：单日自增上限 42.9 亿，绰绰有余
    private static final int COUNT_BITS=32;

    @Resource
    private StringRedisTemplate stringRedisTemplate;   // Redis 客户端：序列号的自增计数器

    // nextId（生成下一个全局 ID）：时间戳左移 32 位拼上序列号，一步到位
    public Long nextId(String keyPrefix) {
        
        // 1.生成时间戳
        LocalDateTime now = LocalDateTime.now(); // 取当前时间：时间戳部分的原料
        // 转成 UTC 秒级时间戳：与 BEGIN_TIMESTAMP 同单位才能相减
        long nowSecond = now.toEpochSecond(ZoneOffset.UTC);
        
        // 与起点相减：得到"距 2022 年的秒数"，远小于绝对时间戳，省出位数给序列号
        long timestamp = nowSecond - BEGIN_TIMESTAMP;

        //2.生成序列号
        // 获取当前日期，精确到天
        String date = now.format(DateTimeFormatter.ofPattern("yyyy:MM:dd"));
        
        // Redis INCR：原子自增——分布式多实例并发调用也不会拿到重复号
        //  keyPrefix = "order",  date = "2026:12:02" → key = "icr:order:2026:12:02"
        //  该 key 存的是一个纯数字，每调用一次就加 1，并把新值返回
        Long count = stringRedisTemplate.opsForValue().increment("icr:" + keyPrefix + ":" + date);

        //3.拼接并返回
        // 位运算拼接：timestamp << 32（时间戳占据高 31 位）| count（序列号填低 32 位），
        //   <<：把 timestamp 的二进制整体往左挪 32 格，右边空出来的 32 格填 0
        //   |：把 count 的二进制填进右边那 32 格空位（因为空位现在是 0，0 | x = x）
        // 生成全局递增（按时间趋势）的 64 位 Long，对数据库索引友好
        return timestamp<<COUNT_BITS | count;
    }
}
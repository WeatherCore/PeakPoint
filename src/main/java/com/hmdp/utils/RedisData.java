package com.hmdp.utils;

import lombok.Data;

import java.time.LocalDateTime;

// ═══════════════════════════════════════════════════════════════════
// RedisData（逻辑过期外壳）—— 缓存击穿"逻辑过期方案"的数据载体。
// 包装思想（装饰器）：不改动任何业务实体，把 Shop 等对象挂进 data 字段、
// 在 expireTime 字段记"逻辑过期时间"，整体序列化为 JSON 存 Redis。
// 写入方：CacheClient#setWithLogicalExpire / ShopServiceImpl#saveShop2Redis；
// 读取方：CacheClient#queryWithLogicalExpire（两段式反序列化）。
// ═══════════════════════════════════════════════════════════════════
@Data
public class RedisData {
    // 逻辑过期时间戳：在它之前=数据新鲜直接返回；之后=触发异步重建（key 本身永不物理过期）
    private LocalDateTime expireTime;   

    // 业务对象本体：Shop/任意类型，序列化后嵌在 JSON 的 data 节点里
    private Object data;   
}

// 它存在的唯一理由：Redis 的过期机制是“物理过期”，不够用：
// 先看没有它会怎样。用 Redis 原生 TTL（SET key json EX 1800）：
//     30 分钟一到 → Redis 物理删除 key → GET 返回 null 
// 问题在于：“key 不存在”这件事有两种含义，Redis 无法区分：
// - 这个店铺从来没缓存过（冷数据）
// - 这个店铺是热点，缓存刚刚过期（热点失效）
// 而两者的正确响应完全不同。第二种情况下，几千个请求会同时发现“没缓存”，一起涌入数据库重建——这就是缓存击穿
// 逻辑过期换了个思路：
//     30 分钟到了 → key 还在，值还在，只是值里有个字段说"我该更新了"
//                 → 所有请求仍然能拿到旧值（不查库）
//                 → 只让一个线程去异步重建
// 要在“值”里记录“我该更新了”，就必须让数据自带一个时间戳。但 Shop 是 @TableName("tb_shop") 的 PO，数据库没有这一列；如果直接加字段，既不符合实体设计，也混入了缓存职责。
// 于是就有了 RedisData：在业务对象外面套一层外壳，外壳里放时间戳。
//     RedisData
//     {
//         expireTime  ← 缓存什么时候该重建（缓存职责）
//         data        ← 业务对象本体，原封不动（业务职责）
//     }
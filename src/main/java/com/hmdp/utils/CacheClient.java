package com.hmdp.utils;

// ═══════════════════════════════════════════════════════════════════
// CacheClient（缓存客户端工具箱）—— 本项目缓存三大难题的"套路模板库"。
// 把"查缓存→未命中→回源数据库→写回缓存"的固定套路封装成泛型方法，
// 调用方只需传入"怎么查库"（Function 回调），缓存策略由本类统一兜底：
//   ① queryWithPassThrough：空值缓存挡缓存穿透（查不到的数据也缓存 2 分钟）；
//   ② queryWithLogicalExpire：逻辑过期 + 互斥锁 + 独立线程池，挡缓存击穿
//      （热点数据永不过期，发现逻辑过期后只让一个线程异步重建，其余返回旧值）；
//   ③ set / setWithLogicalExpire：两种写缓存姿势（普通 TTL / 逻辑过期包装）。
// 这是"模板方法 + 函数式回调"的 Java 落地：变化点（回源方式）抽成参数，
// 不变点（缓存套路）留在模板里。
// 使用方：ShopServiceImpl（queryById 走逻辑过期模板）等。
// ═══════════════════════════════════════════════════════════════════
import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import lombok.extern.slf4j.Slf4j;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

@Slf4j
@Component
public class CacheClient {

    private final StringRedisTemplate stringRedisTemplate; // Redis 客户端：本类一切读写都经它；构造器注入（见下方构造器）

    // 构造器注入：CacheClient 是 @Component 单例，容器启动时把 RedisTemplate"发工牌"发进来
    public CacheClient(StringRedisTemplate stringRedisTemplate) {
        this.stringRedisTemplate = stringRedisTemplate;
    }

    // set（写缓存-普通版）：对象转 JSON 存入，带 TTL——物理过期，到期 Redis 直接删 key
    public void set(String key, Object value, Long time, TimeUnit unit) {
        // 完整 key → "cache:shop:1"
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(value), time, unit); // Redis 写入三件套：JSON 串 + TTL
    }

    // setWithLogicalExpire（写缓存-逻辑过期版）：把业务对象包进 RedisData 外壳并盖上"逻辑过期时间戳"，
    // 不设 TTL——key 在 Redis 里永不过期，"过期与否"由外壳里的 expireTime 字段说了算
    public void setWithLogicalExpire(String key, Object value, Long time, TimeUnit unit) {

        // 设置逻辑过期对象 -- 具体去看 RedisData 类
        RedisData redisData = new RedisData();
        // 组合模式：业务对象原封不动挂在外壳里，实体类不需要任何改动
        redisData.setData(value);
        // 过期时间 = 现在 + 调用方给的有效期（换算成秒）；这只是"逻辑标记"，Redis 不删 key
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(unit.toSeconds(time)));

        // 写入redis
        // 注意：不带 TTL 永久写入——正因如此，逻辑过期方案要求热点数据提前预热，否则 key 永远不存在
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(redisData));
    }

    // 先理解敌人，代码才看得懂。
    // 正常缓存流程：查 Redis → 命中就返回 → 没命中就查库 → 查到了写回 Redis。问题出在"库也没有"的情况：
    //     请求查 id=999（数据库里不存在）
    //         → Redis 没命中（本来就不存在，怎么缓存？）
    //         → 查数据库，0 行
    //         → 不写回缓存（没数据可写）
    //         → 下次请求 id=999→又是一模一样的循环
    // 每一次请求都会打到数据库，缓存等于不存在。这就是缓存穿透 —— 请求"穿透"了缓存，直接打到库上。
    // 攻击者用脚本狂打 id=-1、id=999999 这类不存在的 id，几秒钟就能把 MySQL 打挂。
    // 解法：既然查不到，那就缓存"查不到"这个事实 —— 写一个空字符串 "" 进去，配 2 分钟短 TTL。下次再来，命中这个空串，直接返回 null，不查库

    // 0 人调用的样子
    // queryWithPassThrough（穿透防护模板）：R=返回类型，ID=主键类型，dbFallback=调用方传入的"怎么查库"
    // 适用：任意可能被恶意查询不存在 id 的数据；核心武器：空值缓存
    public <R, ID> R queryWithPassThrough(String keyPrefix, ID id, Class<R> type, Function<ID, R> dbFallback, Long time,
            TimeUnit unit) {

        // 完整缓存键 = 前缀 + 主键，如 cache:shop:1——前缀隔离了不同业务的数据
        String key = keyPrefix + id;

        // 1.尝试从Redis查询商铺缓存，可能会读到我们在上面设置的空字符串 ""
        String json = stringRedisTemplate.opsForValue().get(key);

        // 2.判断缓存是否存在 / 是真实数据？
        if (StrUtil.isNotBlank(json)) {
            // 3.存在，返回商铺信息
            // 命中真实数据：JSON 反序列化直接返回——缓存存在的全部意义就在这条最快路径
            return JSONUtil.toBean(json, type);
        }

        // 走到这里只有两种可能：json 是 ""（我们主动写的空值标记）或 null（key 不存在）——缓存未命中
        // 判断是否为空值
        if (json != null) {
            // [空值缓存] ""即空值标记：说明数据库里根本没有这个 id，
            // 直接返回 null，不查库 —— 恶意打不存在 id 的请求全被这层挡住
            return null;
        }

        // 4.缓存未命中，根据id回源数据库：查什么表、怎么查由调用方的 lambda 决定（如 this::getById）
        R r = dbFallback.apply(id);

        // 5.判断数据库中是否存在
        if (r == null) {
            // 6.不存在，返回错误状态码
            // [防穿透关键笔] 数据库也没有 → 写入空字符串并给 2 分钟 TTL（RedisConstants.CACHE_NULL_TTL）：
            // 后续同 id 的请求会命中这个 ""，在上面的第二个if空值分支直接返回，数据库得到喘息
            stringRedisTemplate.opsForValue().set(key, "", RedisConstants.CACHE_NULL_TTL, TimeUnit.MINUTES);
            return null;
        }

        // 7.存在，写入redis，返回商铺信息
        // 数据库有数据：带 TTL 写回缓存（下次请求走最快路径），并返回
        this.set(key, r, time, unit);

        return r;

    }

    // 缓存重建专用线程池（10 线程）：重建是慢 IO 操作，绝不能占着用户请求线程干——
    // 一句话：一个全项目共用、固定 10 个线程、专门用来"偷偷重建缓存"的后台工人班组
    // static final 单例，全项目共享，避免频繁创建线程的开销
    private static final ExecutorService CACHE_REBUILD_EXECUTOR = Executors.newFixedThreadPool(10);

    // 先弄清它针对的问题，代码才有展开逻辑。
    // 缓存击穿：某个热点 key 在缓存过期的那一瞬间，成千上万个请求同时发现缓存没了，全部涌向数据库重建
    //     t=0    热点店铺缓存过期
    //     t=0+1ms  5000 个并发请求同时 GET → 全部 miss
    //     t=0+2ms  5000 个线程同时 SELECT * FROM tb_shop WHERE id=1
    //             → MySQL 连接池瞬间打满 → 拖垮整台库 → 其他业务全挂
    // 注意区分： 
    //  - 穿透 = 查不存在的数据（queryWithPassThrough 管） 
    //  - 击穿 = 查存在但刚过期的热点数据（本方法管） 
    //  - 雪崩 = 大量 key 同时过期（本项目未处理）
    // 重新想一遍第一步：为什么会有「同时 miss」？ 因为 Redis 把 key 物理删了（TTL 到期）。那么，如果 key 永远不删呢？  
    //      SET cache:shop:1 '{"data":{...},"expireTime":1795950508623}'    ← 不带 EX，永不删
    // 后端的 GET 永远能命中，一行 return shop 就能应付所有请求——数据库完全不受影响
    // 但缓存必须更新，店铺改了名字，不能一辈子返回旧名。所以把“什么时候该更新”写进 value 里：
    //     {
    //          "data": { "id": 1, "name": "川菜馆" },     ← 业务数据
    //          "expireTime": 1795950508623                ← 逻辑过期时间（毫秒时间戳）
    //     }
    // 这就是上一轮讲的 RedisData 信封。“过期”从 Redis 的责任，变成了业务代码的责任

    // queryWithLogicalExpire（击穿防护模板）：逻辑过期 + 互斥锁 + 异步重建三件套
    // 适用：提前预热过的热点数据（如秒杀商铺）；前提：key 已由 setWithLogicalExpire / saveShop2Redis 预热
    public <R, ID> R queryWithLogicalExpire(String keyPrefix, ID id, Class<R> type, Function<ID, R> dbFallback,Long time, TimeUnit unit) {

        // 与穿透模板同样的拼键规则：前缀 + 主键
        String key = keyPrefix + id;

        // 1.尝试从Redis查询商铺缓存
        String json = stringRedisTemplate.opsForValue().get(key);

        // 2.判断缓存是否存在
        if (StrUtil.isBlank(json)) {
            // 3.不存在，[注意] 未命中直接返回 null 而非查库！逻辑过期方案的前提是热点数据已预热，
            // key 不存在说明它本来就不是热点数据 —— 若这里回源查库，击穿防护就白做了
            return null;
        }

        // 4.存在，将json反序列化为对象
        // 两段式反序列化：先拆外壳 RedisData 拿到逻辑过期时间，再把外壳里的 data 还原成业务类型
        RedisData redisData = JSONUtil.toBean(json, RedisData.class);
        // 第二段：外壳里的 data 节点还原成真正的业务对象
        R shop = JSONUtil.toBean((JSONObject) redisData.getData(), type);
        
        // 取出逻辑过期时间戳：判断数据新旧的唯一依据
        LocalDateTime expireTime = redisData.getExpireTime();

        // 5.判断是否过期
        if (expireTime.isAfter(LocalDateTime.now())) {
            // 5.1.过期时间在当前时间之后 = 数据仍然"新鲜"，直接返回店铺信息
            // 逻辑过期时间内：绝大多数请求都走这条最快路径，与物理缓存命中无差别
            return shop;
        }

        // 5.2.已过期，需要返回缓存重建 + 获取互斥锁，防止缓存击穿
        // 锁按 id 细粒度隔离：1 号店重建不影响 2 号店的重建，避免所有线程重建缓存
        String lockKey = RedisConstants.LOCK_SHOP_KEY + id;
        
        // setnx 抢锁：同一时刻只允许一个线程触发重建——这就是"击穿"里挡住并发洪峰的那道闸
        boolean isLock = tryLock(lockKey);

        // 6.2.判断是否获取锁成功
        if (isLock) {
            // 6.3.抢到了，开启独立线程实现缓存重建
            // 把重建任务丢进独立线程池：用户请求线程立即返回旧数据，不等重建——这是"可用性优先"的取舍
            CACHE_REBUILD_EXECUTOR.submit(() -> {
                try {
                    // 查询数据库
                    R r1 = dbFallback.apply(id);
                    // 写入redis
                    // 写回时顺带刷新逻辑过期时间：下一个周期重新计时
                    if (r1 != null) {
                        this.setWithLogicalExpire(key, r1, time, unit);
                    }
                } catch (Exception e) {
                    // 重建失败把异常抛给线程池的未捕获处理器：不影响已返回旧数据的用户请求
                    throw new RuntimeException(e);
                } finally {
                    // 释放锁：必须释放 lockKey，而非缓存键 key
                    // [细节] finally 保证即使重建抛异常也释放锁，否则该 id 的缓存永远无法再被重建
                    unLock(lockKey);
                }
            });

        }
        // else 分支（没抢到锁）：说明别的线程已经在重建了，本线程不打架，直接掉下面的返回旧数据

        // 6.4.返回过期的商铺信息
        // 无论是刚提交了重建任务还是没抢到锁：都先返回旧数据——牺牲短暂一致性，换取数据库永不被击穿
        return shop;

    }

    /**
     * 创建锁
     * 
     * @param key
     * @return
     */
    // tryLock（抢锁）：SETNX + 10 秒 TTL——TTL 是保险丝，持锁线程崩溃后锁也能自动消失
    private boolean tryLock(String key) {

        // 原子命令：不存在才写入，抢锁一步完成
        Boolean flag = stringRedisTemplate.opsForValue().setIfAbsent(key, "1", 10, TimeUnit.SECONDS);
        // hutool 判真：把可能为 null 的 Boolean 安全转成 boolean
        return BooleanUtil.isTrue(flag); 
    }

    /**
     * 封闭锁
     * 
     * @param key
     */
    // unLock（放锁）：直接 DEL——本类场景锁值固定为 "1" 且只在重建线程内释放，简单删除即可；
    // 需要防"误删他人锁"的场景请看 SimpleRedisLock（Lua 比对线程标识后再删）
    private void unLock(String key) {
        stringRedisTemplate.delete(key); // DEL 即放锁：下一个线程的 SETNX 就能成功
    }
}
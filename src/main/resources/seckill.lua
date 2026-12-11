-- ═══════════════════════════════════════════════════════════════════
-- seckill.lua（秒杀资格原子校验脚本）—— 防超卖的根基。
-- 被 VoucherOrderServiceImpl 静态块加载，经 stringRedisTemplate.execute 执行：
-- Redis 把整个脚本当一条命令运行，执行期间不插入其他命令——天然事务，
--  "判库存 → 判一人一单 → 扣库存 → 记名单"四步之间不存在并发插队窗口。
--
-- 参数（Java 侧 ARGV 传入）：
--   ARGV[1] = 优惠券 id
--   ARGV[2] = 用户 id
-- 返回码契约（Java 侧按码翻译错误信息）：
--   0  = 资格校验通过（已扣库存、已记名单）
--   1  = 库存不足
--   2  = 重复下单（一人一单命中）
--   -1 = 库存 key 不存在（预热缺失/异常）
-- ═══════════════════════════════════════════════════════════════════

-- 1.参数列表
--优惠券id
local voucherId=ARGV[1]
--用户id
local userId=ARGV[2]

-- 2.数据key
--库存key
-- 与 Java 预热侧 RedisConstants.SECKILL_STOCK_KEY 严格对应秒杀实时库存：seckill:stock:{券id}
local stockKey='seckill:stock:' .. voucherId
--订单key
-- 一人一单名单：seckill:order:{券id}，Set 结构，member=已下单用户 id
local orderKey='seckill:order:' .. voucherId

-- 3.脚本业务
-- redis.call(命令名, 参数...) = 执行一条 Redis 命令，等价于 Redis 命令：GET seckill:stock:10
--     Redis 里的情况	    get 返回给 Lua 的值	      类型
--   key 存在，值是 "100"	    "100"	             string
--     key 不存在              	false	        boolean（不是 nil！）
--   key 存在但是个 List/Hash	抛异常	              error 
-- tonumber(x) = 把字符串转数字，如果 x 不是字符串则抛异常 nil
local stock = tonumber(redis.call('get', stockKey))

-- 什么时候会走到这里？三种情况：
-- 1.应用启动时预热失败了 —— @PostConstruct preloadSeckillVouchers() 没把库存写进 Redis；
-- 2.这个 voucherId 根本不是秒杀券 —— 从来没有 seckill:stock:{id} 这个 key（但这种情况通常已经被 checkTimeWindow 挡住了）；
-- 3.库存值被写坏了 —— 有人手动 SET seckill:stock:10 abc，tonumber 转不了 → nil。
-- 注意：第三种情况会被伪装成第一种。 数据损坏和预热缺失返回同一个 -1，Java 侧统一翻译成“秒杀失败”。这是故障排查上的一个坑——线上看到大量 -1 时，你分不清是没预热还是数据坏了
if stock == nil then
    return -1
end

-- 库存售罄，返回1：Java 侧翻译为 Result.fail("库存不足")
-- 为什么是 <= 0 而不是 == 0？ 防御性写法。万一因为某些 bug 库存被扣成负数（-1、-5），== 0 会漏掉，继续往下扣，越欠越多。<= 0 一网打尽
if (stock<= 0) then
    return 1
end

--3.3.判断用户是否下单
-- SISMEMBER seckill:order:10 5 的意思是："用户 5 是否在 seckill:order:10 这个 Set 里？"，Set 里存的是用户 ID
-- 返回值只有两种：
--   1 = 在（已下单过）
--   0 = 不在（还没下单）
if(redis.call('sismember',orderKey,userId)==1) then
    -- 存在，说明重复下单，返回2，一人一单命中：Java 侧翻译为 Result.fail("不能重复下单")
    return 2
end
-- 这个命令是 O(1) 的——Set 的底层是哈希表，判断成员存在与否是常数时间，不管 Set 里有一万人还是十万人。
-- 为什么不用数据库查？ SELECT * FROM tb_voucher_order WHERE user_id=? AND voucher_id=? 是磁盘 IO + 索引查找，在高并发下会打垮数据库。用 Redis Set 是纯内存操作。
-- 为什么用 Set 而不是 List？ List 判断"是否包含"需要遍历（O(n)），Set 是 O(1)。数据结构选型在这里很关键


-- 3.5.扣库存 incrby stockKey -1
-- [原子核心①] 扣减库存：走到这里说明库存 >0 且非重复 —— 扣减必然成功；
-- 由于整个脚本是原子的，"判断"与"扣减"之间没有任何并发窗口（这正是Java 版"先查再扣"做不到的，也是为什么资格校验必须下沉到 Lua）
redis.call('incrby',stockKey,-1)

-- 3.6.下单(保存)用户
--  SADD seckill:order:10 5 = 把用户 5 加入 seckill:order:10 这个 Set
-- [原子核心②] 记入一人一单名单：与扣库存在同一原子事务里——
--  同一用户并发两次请求，只有一个能走完这两步，另一个在 SISMEMBER 就被挡住，如果扣库存和记名单分开成两条独立命令，就可能出现：A 扣了库存，还没记名单；B 读库存还有货，检查名单是空的，也扣库存——用户 5 抢到了两单
redis.call('sadd',orderKey,userId)
-- 给名单设置 TTL：30 天（覆盖活动周期 + 售后处理期）
redis.call('expire',orderKey,2592000)   -- 2592000 秒 = 30 天


-- 3.8. 返回 0 表示秒杀资格校验通过
-- 通过：Java 侧随即组装订单发 RabbitMQ——资格已到手，落库交给消费者
return 0

-- ─────────────────────────────────────────────────────────────
-- 完整执行链路：
--   Java: seckillVoucher → execute(SECKILL_SCRIPT, [], 券id,用户id,订单id)
--     ↓ 本脚本原子执行
--   库存判断 → 一人一单判断 → 扣库存 → 记名单 → 设置名单 TTL
--     ↓ return 0/1/2/-1
--   Java: 按返回码翻译 Result；0 则发 MQ 异步落库
-- ─────────────────────────────────────────────────────────────

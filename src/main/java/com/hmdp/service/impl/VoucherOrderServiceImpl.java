package com.hmdp.service.impl;

// ═══════════════════════════════════════════════════════════════════
// VoucherOrderServiceImpl（秒杀订单服务）—— 全项目技术含金量最高的一站。
// 用户 POST /voucher-order/seckill/{id} 进来后，这里完成三件事：
//   ① 启动预热：@PostConstruct 把秒杀券库存灌进 Redis（Lua 才有米下锅）；
//   ② 资格校验：执行 seckill.lua，在 Redis 里原子完成
//      "判库存 → 判一人一单 → 扣库存 → 记名单"，把超卖/重复单挡在数据库之外；
//   ③ 异步落库：资格通过只发 RabbitMQ 消息，用户请求线程立即返回订单号，
//      订单真正入库由 SeckillVoucherListener 消费完成（数据库写压力被队列削峰）。
// 配套阅读：resources/seckill.lua（原子脚本）、config/QueueConfig.java（MQ 拓扑）、
//           listener/SeckillVoucherListener.java（消费端）——四者构成完整秒杀链路，
//           全景图见 ZHIDAO.md 第 4.1 节。
// ═══════════════════════════════════════════════════════════════════
import com.hmdp.config.QueueConfig;
import com.hmdp.dto.Result;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.mapper.VoucherOrderMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.RedisConstants;
import com.hmdp.utils.RedisIdWorker;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import javax.annotation.PostConstruct;
import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

/**
 * 订单服务：秒杀下单使用 Lua 校验库存与一人一单，
 * 校验通过后异步发送到 RabbitMQ 由监听器创建订单、扣减库存。
 */
@Slf4j
@Service
public class VoucherOrderServiceImpl extends ServiceImpl<VoucherOrderMapper, VoucherOrder> implements IVoucherOrderService {

    @Resource
    private ISeckillVoucherService seckillVoucherService;
    // 秒杀券服务：预热时全量查券、时间窗校验 getById、消费端扣库存的 update 入口

    @Resource
    private org.springframework.amqp.rabbit.core.RabbitTemplate rabbitTemplate;
    // MQ 发送器：资格通过后把订单投到 X 交换机（JSON 序列化由 QueueConfig 的转换器统一处理）

    @Resource
    private RedisIdWorker redisIdWorker;
    // 全局 ID 生成器：订单号 = 时间戳<<32 | Redis 按天自增序列（见 utils/RedisIdWorker.java）

    @Resource
    private StringRedisTemplate stringRedisTemplate;
    // Redis 客户端：执行 Lua 脚本、预热库存全靠它

    // 秒杀校验脚本：判断库存、一人一单；通过后扣减 Redis 库存并记录下单人。
    private static final DefaultRedisScript<Long> SECKILL_SCRIPT;

    // 静态块只执行一次：脚本内容在类加载时读入并常驻，避免每次秒杀都读磁盘/重复解析
    static {
        SECKILL_SCRIPT = new DefaultRedisScript<>();
        // 从 classpath 加载 resources/seckill.lua——整个文件会在 Redis 端原子执行
        SECKILL_SCRIPT.setLocation(new ClassPathResource("seckill.lua"));
        // 返回类型声明为 Long：Lua 的 return 0/1/2/-1 映射成 Java 的 Long，调用方按码翻译错误信息
        SECKILL_SCRIPT.setResultType(Long.class);
    }

    // PostConstruct方法在「依赖注入全部完成之后、Bean 对外投入使用之前」执行一次
    // 应用启动时，把所有秒杀券的库存从 MySQL 复制到 Redis；
    // 但如果 Redis 里已有，就不覆盖，避免覆盖 Redis 中已扣减的实时库存。
    //       为什么必须有它：seckill.lua 脚本只读 Redis，不查 MySQL。如果启动时没有把库存写入 Redis，那么每次秒杀请求都会命中 stock == nil，返回 -1，Java 侧翻译成“秒杀失败”
    @PostConstruct
    public void preloadSeckillVouchers() {

        // 启动即全量查秒杀券表
        //  list() 是 MyBatis-Plus IService 提供的方法，等价于：SELECT * FROM tb_seckill_voucher
        List<SeckillVoucher> vouchers = seckillVoucherService.list();

        // 空库提前返回，它不代表出错，而是库里确实没有券
        if (vouchers == null || vouchers.isEmpty()) {
            log.info("秒杀优惠券缓存预热完成，数据库中没有秒杀优惠券数据");
            return;
        }
        
        // 真实写入计数器：区分"首次预热"与"重启已有缓存"两种情况
        int loaded = 0;
        
        // 逐券预热：库存值以 DB 为初始真相，写入时机交给下面的 setIfAbsent 决定
        for (SeckillVoucher voucher : vouchers) {

            // 拼 key：seckill:stock:{voucherId}，与 seckill.lua 里的 stockKey 严格一一对应
            String key = RedisConstants.SECKILL_STOCK_KEY + voucher.getVoucherId();

            // setIfAbsent（即 SETNX）：key 不存在才写 —— 应用重启不会把已扣减的库存覆盖回满库存，
            // 因为落库是异步的，由 MQ 消费端慢慢写，所以 Redis 永远比 DB 更“新”。重启时如果拿 DB 的旧值去覆盖 Redis 的新值，就等于把已经卖出去的券重新卖了。setIfAbsent 的语义正好是“只在没有的时候初始化，有的话绝不碰”，完美对应“预热”
            Boolean set = stringRedisTemplate.opsForValue().setIfAbsent(key, voucher.getStock().toString());

            // setIfAbsent 返回 true = 本次真写入了；false = key 已存在（重启场景），跳过不覆盖
            if (Boolean.TRUE.equals(set)) {
                // 计数"本次真正写入"的券数：日志里 loaded < size 说明其余券的 Redis 库存已存在（重启场景的正常表现）
                loaded++;
            }
        }
        
        // 日志会打出两个数字，用来判断当前处于哪种情况：首次预热/重启已有缓存
        log.info("秒杀优惠券缓存预热完成，共 {} 个，实际写入 {} 个", vouchers.size(), loaded);
    }

    // seckillVoucher（秒杀下单总入口）：时间窗→Lua 资格校验→发 MQ 三段式，数据库全程不碰——削峰的根基
    @Override
    public Result seckillVoucher(Long voucherId) {

        // 时间窗校验（DB 查询，秒杀未开始/已结束直接拒绝，不进 Redis）
        Result timeCheck = checkTimeWindow(voucherId);

        // 非 null = 时间窗不合法，错误信息已随 Result 带上，快速失败
        if (timeCheck != null) {
            return timeCheck;
        }
        
        // 获取用户id：从 ThreadLocal 取当前登录用户
        //  能直接 .getUser().getId() 而不判空的原因：/voucher-order/** 不在 MvcConfig 的白名单里，未登录的请求在 LoginInterceptor 就被 401 挡掉了，走不到这行。这是个隐式约定——一旦有人把该路径加进白名单，这里立刻会 NPE
        Long userId = UserHolder.getUser().getId();

        // 获取生成全局唯一订单号：Lua 通过后要立即组单发 MQ，订单号必须在脚本执行前就绪才能一并传参
        long orderId = redisIdWorker.nextId("order");

        // 执行 Lua 原子校验（本方法的核心）
        //   KEYS 列表 = 空），ARGV[1]=券id, ARGV[2]=用户id, ARGV[3]=订单id
        //     [原子边界] 以下四步在 Redis 单线程里一口气执行，任何并发请求无法插到中间：
        //     判库存 → 判一人一单 → 扣库存 → 记名单（对应 seckill.lua 第 15-38 行）——防超卖的根基
        Long result = stringRedisTemplate.execute(
                SECKILL_SCRIPT,
                Collections.emptyList(),
                voucherId.toString(), userId.toString()
        );

        // 翻译返回码：0=成功，1=库存不足，-1=系统异常
        // 为什么要这行？execute 的返回是 Long（因为 setResultType(Long.class)）。理论上 Lua return 0 会给回 0L，但异常情况下可能返回 null：连接中断、脚本编译失败、序列化问题等。直接 result.intValue() 会 NPE，所以先兜底成 -1
        int r = result == null ? -1 : result.intValue();

        // 非 0 = 无购买资格，内层按返回码翻译具体原因
        if (r != 0) {
            // Lua 返回 1：库存不足（seckill.lua 中 stock<=0 分支）
            if (r == 1) {
                return Result.fail("库存不足");
            }
            // Lua 返回 2：该用户已在 seckill:order:{id} 名单里，一人一单判重命中
            if (r == 2) {
                return Result.fail("不能重复下单");
            }
            // 其余返回码（-1 等）：库存 key 不存在（预热缺失）等异常场景，统一话术不暴露细节
            return Result.fail("秒杀失败");
        }
        // 0 = 有购买资格，继续下单


        // 只组装"资格通过"的最小快照订单 —— 此刻数据库里还没有任何订单记录，落库是消费端的事
        VoucherOrder order = new VoucherOrder();
        order.setId(orderId);           // 主键 IdType.INPUT：手工塞 RedisIdWorker 的号，消费端幂等查重全靠它
        order.setUserId(userId);        // 归属快照：这是谁的订单
        order.setVoucherId(voucherId); // 商品快照：买的是哪张券
        // 只塞了三个字段，其余字段（payType、status、createTime、updateTime）都留空。为什么？因为数据库表 tb_voucher_order 上有默认值。
        // 消费端 save(order) 时，MyBatis-Plus 只会 insert 非 null 的字段，null 字段走数据库默认值。消息体越小，序列化和网络传输越快——这是秒杀场景的常识
        
        try {
            // 发消息给 RabbitMQ，因为属于跨网络外部调用，必须兜异常：MQ 宕机不能让请求线程裸奔
            //  投递到 X 交换机、路由键 XA → QA 队列（QA 带 10s TTL 与死信路由，拓扑见 QueueConfig）
            rabbitTemplate.convertAndSend(QueueConfig.X_EXCHANGE, QueueConfig.QUEUE_A_BINDING_KEY, order);
                // convertAndSend("X", "XA", order)
                //     ↓
                // X 交换机（Direct：路由键精确匹配）
                //     ↓ 匹配到绑定 XA
                // QA 队列（带 10s TTL + 死信路由）
                //     ↓
                // SeckillVoucherListener#receivedA 消费端（监听 QA 队列）

        // 捕获发送阶段一切异常（连接断开/交换机不存在/序列化失败）
        } catch (Exception e) {   
            // 抛异常让用户感知失败；更严格的"事务消息/本地消息表"方案讨论见 ZHIDAO.md Q4
            log.error("发送 RabbitMQ 消息失败，订单ID: {}", orderId, e);
            // 向上抛：由 WebExceptionAdvice 统一转"服务器异常"，让用户感知秒杀失败
            throw new RuntimeException("发送消息失败");   
        }
        
        // 4.返回订单号给前端（实际下单异步处理）
        // 注意此刻数据库里没有任何订单记录。 用户拿到的只是一个“出票凭证”，订单真正落库要等 MQ 消费者处理，这正是削峰的意义
        return Result.ok(orderId);
    }

    /**
     * 校验秒杀是否在有效时间窗内。
     * @return 时间窗不合法时返回错误 Result，合法时返回 null
     */
    private Result checkTimeWindow(Long voucherId) {

        // DB 查券信息
        //  getById 是 MyBatis-Plus IService 方法，实际执行：SELECT voucher_id, stock, create_time, begin_time, end_time, update_time FROM tb_seckill_voucher WHERE voucher_id = ?
        SeckillVoucher voucher = seckillVoucherService.getById(voucherId);

        // 秒杀表无记录：券不存在或它不是秒杀券
        if (voucher == null) {
            return Result.fail("优惠券不存在");
        }

        // 统一取服务端时间：客户端时间不可信，防提前抢购
        LocalDateTime now = LocalDateTime.now();
        
        // 双重判空：
        //  beginTime 未配置(null) 视为随时可抢购
        //  isBefore 未到开始时间：提前抢购直接拒绝
        if (voucher.getBeginTime() != null && now.isBefore(voucher.getBeginTime())) {
            return Result.fail("秒杀尚未开始");
        }
        
        // 双重判空：
        //  未配置结束时间视为长期有效
        //  已过结束时间：过期秒杀拒绝
        if (voucher.getEndTime() != null && now.isAfter(voucher.getEndTime())) {
            return Result.fail("秒杀已结束");
        }

        // 返回 null = 时间窗合法；调用方以"是否为 null"判断放行与否
        // 好处是错误信息不用二次拼装。如果返回 boolean，调用方还得自己决定 "尚未开始" 还是 "已结束"
        return null;
    }
}

// ─────────────────────────────────────────────────────────────
// 完整秒杀链路（本类 + 消费者，背下来面试用）：
//   VoucherOrderController#seckillVoucher
//       ↓
//   checkTimeWindow      时间窗校验（DB，前置过滤）
//       ↓
//   RedisIdWorker#nextId 生成全局订单号
//       ↓
//   seckill.lua          [原子] 判库存→判一人一单→扣库存→记名单（返回 0/1/2/-1）
//       ↓ r==0
//   convertAndSend       订单消息 → X 交换机 → QA（滞留 10s 转 QD 死信）
//       ↓
//   SeckillVoucherListener#handleOrder
//   [事务] 幂等查重 → 订单落库 → stock>0 条件扣库存 → basicAck
// ─────────────────────────────────────────────────────────────

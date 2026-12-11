package com.hmdp.listener;

// ═══════════════════════════════════════════════════════════════════
// SeckillVoucherListener（秒杀订单消费者）—— 秒杀链路的"出票大厅"。
// VoucherOrderServiceImpl 只负责 Redis 资格校验 + 发消息，订单真正落库、
// 数据库库存真正扣减都发生在本类。两个 @RabbitListener 分别监听：
//   QA（正常队列）：秒杀洪峰按 concurrency=5、prefetch=10 的节奏慢慢消化；
//   QD（死信队列）：在 QA 里滞留 10 秒未被消费的消息自动转入这里二次消费，
//                   相当于自带一层"延迟重试"兜底。
// 两个消费者共用 handleOrder：事务内幂等查重 → 订单落库 → 条件扣库存 → 手动 ACK。
// 线程模型：本类全部方法运行在 RabbitMQ 监听容器线程上（非用户请求线程），
//           消费失败不会让用户请求报错——用户早已拿到"出票凭证"（订单号）。
// 配套阅读：config/QueueConfig.java（拓扑）、service/impl/VoucherOrderServiceImpl.java（生产端）。
// ═══════════════════════════════════════════════════════════════════
import com.hmdp.config.QueueConfig;
import com.hmdp.entity.VoucherOrder;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherOrderService;
import com.rabbitmq.client.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.annotation.Resource;
import java.io.IOException;

@Component
@Slf4j
public class SeckillVoucherListener {

    // 编程式事务模板：为什么不用 @Transactional？监听方法是框架反射调用的 private 入口，
    // AOP 代理在同类内部调用（this.handleOrder）时不生效，编程式事务能精确圈定边界且不依赖代理
    private final TransactionTemplate transactionTemplate;

    @Resource
    private ISeckillVoucherService seckillVoucherService;
    // 秒杀券服务：消费端用它做 stock>0 的条件扣减（数据库层防超卖）

    @Resource
    private IVoucherOrderService voucherOrderService;
    // 订单服务：幂等查重 getById + 订单落库 save

    @Resource
    private MessageConverter messageConverter;
    // 消息转换器：QueueConfig 里注册的 Jackson2JsonMessageConverter，MQ 字节 → VoucherOrder 对象

    // SeckillVoucherListener（构造器）：Spring 注入事务管理器，包一层 TransactionTemplate 备用
    public SeckillVoucherListener(PlatformTransactionManager transactionManager) {
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        // 编程式事务就绪：后续 execute() 包住"幂等查重+落库+扣库存"三步
    }

    /**
     * 正常队列消费者：监听 QA——秒杀消息的第一落点
     */
    @RabbitListener(queues = QueueConfig.QUEUE_A)
    public void receivedA(Message message, Channel channel) {
        this.handleOrder(message, channel);   // 与死信消费者共用同一份落库逻辑，保证两条路径行为完全一致
    }

    /**
     * 死信队列消费者（延迟重试后的补偿处理）：监听 QD——QA 里滞留 10s 的消息超时后流转到这里，做延迟重试
     */
    @RabbitListener(queues = QueueConfig.DEAD_LETTER_QUEUE_D)
    public void receivedD(Message message, Channel channel) {
        this.handleOrder(message, channel);   // 逻辑与正常消费完全相同：幂等查重保证重试不会重复落库
    }

    /**
     * 统一的订单落库 + 库存扣减逻辑。
     * 采用手动确认：处理成功 basicAck；任何异常 basicNack(requeue=false) 丢弃，避免毒消息被无限重投阻塞队列。
     * 注意：这里必须用编程式事务，因为 @Transactional 靠 AOP 代理实现。而 handleOrder 是同类内部调用
     */
    private void handleOrder(Message message, Channel channel) {

        // deliveryTag：本次投递的"签收单号"，ACK/NACK 都凭它指定确认哪条消息
        long deliveryTag = message.getMessageProperties().getDeliveryTag();

        // 整个"解析+落库"包进大 try：任何一步失败都统一走 NACK 丢弃分支，绝不让异常冲垮容器
        try {
            
            // JSON 反序列化：把 MQ 消息体还原成订单对象（转换器由 QueueConfig 统一提供，支持 LocalDateTime）
            //   因为 fromMessage 的返回类型是 Object（转换器不知道你要什么类型）。转换器内部是靠消息头里记录的类名来决定反序列化成什么的——这也是 Jackson2JsonMessageConverter 的机制
            VoucherOrder voucherOrder = (VoucherOrder) messageConverter.fromMessage(message);

            // 取出券 id：事务里条件扣库存的 where 条件
            Long voucherId = voucherOrder.getVoucherId();

            // 幂等校验 + 落库与扣减库存在同一事务：重复消费时按订单ID去重
            //    [事务边界] 三步同生共死：幂等查询、订单落库、扣库存任一失败整体回滚，
            //           消息不会被 ACK，交给死信队列重试——不会出现"有单没扣库存"的中间态
            Boolean duplicated = transactionTemplate.execute(status -> {

                // 幂等挡板第 1 道：订单号主键查重 —— MQ 是"至少一次投递"，重试/死信会导致同一单到达多次
                if (voucherOrderService.getById(voucherOrder.getId()) != null) {
                    // 已存在：返回 true 标记"重复"，本次直接跳过落库（消息仍会被 ACK）
                    return true;
                }

                // 幂等通过，订单落库：此刻订单号作为主键落库成功，同号再来的消息全部命中上面的查重
                // save 是 MyBatis-Plus IService 的方法，等价于：INSERT INTO tb_voucher_order (id, user_id, voucher_id) VALUES (9001, 5, 10)
                voucherOrderService.save(voucherOrder);
                // 为什么没接收返回值？因为 save 失败时抛异常（不是返回 false）。异常会直接跳出 Lambda → 事务回滚 → 走 catch。所以不需要判断。

                // 防超卖最后防线：条件更新 stock = stock-1 WHERE voucher_id=? AND stock>0
                //   [双保险] Lua 已在 Redis 层挡过一次超卖，这里是数据库层的第二道闸——影响行数为 0 即库存已尽，update() 返回 false，库存永远不会被扣成负数
                boolean success = seckillVoucherService.update()            // 
                            .setSql("stock = stock - 1")    // 设置 SET 子句 set stock = stock - 1。setSql 是直接拼原始 SQL（不作为参数绑定）
                            .eq("voucher_id", voucherId)    // WHERE voucher_id = 10
                            .gt("stock", 0)                 // AND stock > 0 ← 这道闸门是全方法的关键
                            .update();                      // 执行 SQL，返回 boolean（true = 影响行数 > 0）
                            
                // 先搞清楚 update() 返回 false 的三种场景：
                //          场景	                       触发条件	                       概率
                //       DB 库存已 0	        Redis 与 DB 不一致，且该券已售罄	        罕见
                //    voucher_id 不存在	           券被删了，但消息还在队列里	            罕见
                //  Redis 与 DB 库存不同步	  预热失败、运营手动改库、Redis 重启丢数据	    中等
                // 影响行数为 0，实际效果是：订单已经落库，而数据库库存一条都没扣
                if (!success) {

                    // ① 把订单标记为"库存异常"，而不是留在"正常未支付"
                    voucherOrderService.update()
                            .set("status", 9) // 9 = 库存异常（需扩展表注释）
                            .eq("id", voucherOrder.getId())
                            .update();

                    // ② 日志带齐三个关键字段，便于定位到具体哪一单
                    log.error("库存扣减失败已标记异常，orderId={}, userId={}, voucherId={}",
                            voucherOrder.getId(), voucherOrder.getUserId(), voucherId);
                }
                
                // 本次真实落库（非重复消息）
                return false;
            });
            // 在这一行，事务已经提交了

            // true = 这条消息是重试/死信带来的重复单，落库已跳过，直接返回 true
            if (Boolean.TRUE.equals(duplicated)) {
                // 单纯重复消息打日志：这是 MQ 重试的正常现象，幂等挡板已把它挡在数据库之外
                log.info("订单已存在，跳过重复处理，orderId: {}", voucherOrder.getId());
            }
            
            // 处理成功，手动确认消息
            //   basicAck：签收消息，Broker 才真正把它出队——manual ACK 模式下不签收就一直在队列里
            channel.basicAck(deliveryTag, false);

        // 兜底大闸：反序列化/落库/ACK 前的一切异常都到这儿，消息绝不被静默吞掉：记下完整堆栈便于排查死信来源
        } catch (Exception e) {   
            
            // 记录异常日志
            log.error("消费异常，拒绝并丢弃消息，deliveryTag: {}", deliveryTag, e);

            // NACK 本身也是一次网络调用，同样可能失败，再兜一层
            try {   
                // "转给死信队列重试一次"，不是丢弃：死信队列里的消息，Broker 依然会重新投递
                channel.basicNack(deliveryTag, false, false);

            // 连 Broker 都失联：放弃 NACK，消息留在 unacked 状态等连接恢复后重投递
            } catch (IOException ioEx) {   
                // 连 Broker 都连不上了：只能记日志，消息留在未确认状态，连接恢复后 Broker 会重新投递
                log.error("basicNack 失败，deliveryTag: {}", deliveryTag, ioEx);
            }
        }
    }
}

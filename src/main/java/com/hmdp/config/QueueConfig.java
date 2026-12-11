package com.hmdp.config;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.HashMap;

// ═══════════════════════════════════════════════════════════════════
// QueueConfig（RabbitMQ 拓扑声明）—— 异步秒杀的"快递网络蓝图"。
// 它告诉 RabbitMQ：我要建哪些交换机、哪些队列、它们怎么连、消息过期后去哪（启动时自动向 Broker 注册，无需手动建）：
//
//   秒杀消息 ──routingKey=XA──► X(Direct) ──► QA 普通队列
//                                            │ ① x-message-ttl = 10s（消息滞留 10 秒）
//                                            │ ② x-dead-letter-exchange = Y（死后去哪）
//                                            │ ③ x-dead-letter-routing-key = YD（死信路由键）
//                                            ▼ 消费失败/超时未消费
//                            Y(Direct) ──routingKey=YD──► QD 死信队列（延迟重试兜底）
//
// 附带统一 JSON 消息转换器：订单对象序列化为 JSON 投递（支持 LocalDateTime），
// 生产端 rabbitTemplate 与消费端 @RabbitListener 共用，两端编解码一致。
// ═══════════════════════════════════════════════════════════════════
@Configuration
public class QueueConfig {

    //普通交换机名称
    public static final String X_EXCHANGE = "X";   // 正常业务交换机：秒杀订单消息的入口
    //死信交换机名称
    public static final String Y_DEAD_LETTER_EXCHANGE = "Y";   // 死信交换机：收容 QA 里滞留过期的消息
    //普通队列名称
    public static final String QUEUE_A = "QA";   // 正常队列：消费者 receivedA 监听这里
    //死信队列名称
    public static final String DEAD_LETTER_QUEUE_D = "QD";   // 死信队列：消费者 receivedD 监听这里
    //普通队列绑定路由键
    public static final String QUEUE_A_BINDING_KEY = "XA";   // X 交换机 → QA 的路由键：发消息时必须精确带上
    //死信路由键
    public static final String DEAD_LETTER_ROUTING_KEY = "YD";   // Y 交换机 → QD 的路由键：由 QA 的死信配置自动使用

    // 为什么要抽成常量？ 因为消费端/生产端要用：
        // // SeckillVoucherListener 里
        // @RabbitListener(queues = QueueConfig.QUEUE_A)          // 引用 "QA"
        // @RabbitListener(queues = QueueConfig.DEAD_LETTER_QUEUE_D)  // 引用 "QD"
        // // VoucherOrderServiceImpl 里
        // rabbitTemplate.convertAndSend(
        //     QueueConfig.X_EXCHANGE,              // "X"
        //     QueueConfig.QUEUE_A_BINDING_KEY,     // "XA"
        //     order
        // );

    /**
     * 声明x交换机
     * @return
     */
    // xExchange（正常交换机）：Direct 类型——路由键精确匹配，一条消息只去一个队列
    @Bean("xExchange")//别名和方法名取一样
    public DirectExchange xExchange() {
        // 启动时向 Broker 声明 名字 "X"，类型 Direct 的交换机（已存在则复用）
        return new DirectExchange(X_EXCHANGE);   
    }

    /**
     * 声明y交换机
     * @return
     */
    // yExchange（死信交换机）：同样是 Direct 类型，专门接收 QA 转投的死信
    @Bean("yExchange")//别名和方法名取一样
    public DirectExchange yExchange() {
        // 名为 Y 的死信交换机
        return new DirectExchange(Y_DEAD_LETTER_EXCHANGE);   
    }

    /**
     * 声明队列A
     * @return
     */
    // queueA（普通队列）：秒杀消息的主战场，三个 arguments 是"死信延迟重试"的全部机关
    @Bean("queueA")
    public Queue queueA() {
        
        // 因为 RabbitMQ 的队列有一堆可选设置，多到没法用方法参数一个个传。所以用一个 Map 装起来：
        final HashMap<String, Object> arguments = new HashMap<>();
        //设置死信交换机：消息死亡后（被拒绝且不重回队列 / TTL 到期 / 队列超长）投递到 Y 交换机
        arguments.put("x-dead-letter-exchange",Y_DEAD_LETTER_EXCHANGE);
        //设置死信RoutingKey：死信投递时改用 YD 路由键：确保能路由进 QD（与 QD 的绑定键一致）
        arguments.put("x-dead-letter-routing-key", DEAD_LETTER_ROUTING_KEY);
        //设置TTL设置10秒过期
        arguments.put("x-message-ttl",10000);

        return QueueBuilder.durable(QUEUE_A)   // durable：持久化队列，Broker 重启队列不丢
                .withArguments(arguments)
                .build();
        // 等价于下面这个带参数的写法
        // new Queue("QA", true, false, false, arguments); 
    }

    /**
     * 声明死信队列 queueD，注意：没有 arguments
     * - 没有 x-dead-letter-exchange → QD 里的消息再成死信就真的丢了（没有第二次机会）
     * - 没有 x-message-ttl → QD 里的消息不会过期
     * 这是设计上的“最后一站”：
     * @return
     */
    @Bean("queueD")
    public Queue queueD(){
        return QueueBuilder.durable(DEAD_LETTER_QUEUE_D)   // 同样持久化：死信也是不能丢的资产
                .build();   // 无额外 arguments：死信在这里要么被消费掉，要么 ACK 丢弃，不再二次转发
    }

    /**
     * queueABindingX（绑定①）：QA ← X 交换机，路由键 XA——生产端发消息时的寻址依据
     * @param queueA
     * @return
     */
    @Bean
    public Binding queueABindingX(@Qualifier("queueA")Queue queueA, @Qualifier("xExchange") DirectExchange xExchange){
        // 「把 queueA 绑到 xExchange 上，用路由键 XA」
        return BindingBuilder.bind(queueA).to(xExchange).with(QUEUE_A_BINDING_KEY);
    }

    /**
     * queueDBindingY（绑定②）：QD ← Y 交换机，路由键 YD——死信自动流转的通道
     * @param queueD
     * @return
     */
    @Bean
    public Binding queueDBindingY(@Qualifier("queueD")Queue queueD,@Qualifier("yExchange") DirectExchange yExchange){
        return BindingBuilder.bind(queueD).to(yExchange).with(DEAD_LETTER_ROUTING_KEY); 
    }

    // messageConverter（统一 JSON 消息转换器，替代手写 JSON 字符串）：RabbitTemplate 发送 + @RabbitListener 接收共用，
    // 订单对象 ↔ JSON 字节流的双向翻译官——没有它，VoucherOrder 在 MQ 里就是一坨解析不了的二进制
    @Bean
    public MessageConverter messageConverter() {
        // Jackson 核心对象：序列化规则都在它身上配置
        ObjectMapper mapper = new ObjectMapper();
        // 注册 jsr310 模块：LocalDateTime 才能被 Jackson 认识，否则默认用时间戳
        mapper.registerModule(new JavaTimeModule());
        // 关闭时间戳输出：默认 long 型，改成 ISO 字符串输出 "2026-01-01T00:00:00" 而不是数字时间戳
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        // 包装成 Spring AMQP 认识的转换器：发送/接收自动走 JSON
        return new Jackson2JsonMessageConverter(mapper);  
    }
}


// 死信（Dead Letter）是什么
//  死信就是一封信被退回来了。在 RabbitMQ 里，一条消息成为“死信”只有三种情况
// 1.被消费者拒绝，且 requeue=false（拒绝且不重新入队）
// 2.TTL 过期（在队列里待到超时）
// 3.队列超长（超过 x-max-length）
// 成为死信后，如果队列配置了 x-dead-letter-exchange，消息会被转投到另一个交换机，而不是直接扔掉。这就是“死信队列”的由来
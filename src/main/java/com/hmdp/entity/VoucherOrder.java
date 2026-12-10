package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.io.Serializable;
import java.time.LocalDateTime;


// ═══════════════════════════════════════════════════════════════════
// VoucherOrder（秒杀订单）—— tb_voucher_order 表映射（PO），秒杀链路的最终产物。
// [主键是重点] IdType.INPUT：id 不用自增，而是 RedisIdWorker 预生成的
// 时间戳<<32|序列号。这个号在发 MQ 之前就定好了，所以重投的消息带着同一个 id，
// 消费端 getById 才能查重——订单号本身就是幂等键。
// 前端拿到 orderId 时，这行数据很可能还没落库（"出票凭证"≠"已下单"）。
// [索引缺口] 建表没有 (user_id, voucher_id) 唯一索引，一人一单只由 Redis Set 把关。
// ═══════════════════════════════════════════════════════════════════
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("tb_voucher_order")
public class VoucherOrder implements Serializable {

    private static final long serialVersionUID = 1L;   // 序列化版本号：实体随 MQ 消息流转时的兼容标记

    /**
     * 主键
     */
    @TableId(value = "id", type = IdType.INPUT)
    private Long id;   // 手工订单号：同时是消费端幂等查重的依据

    /**
     * 下单的用户id
     */
    private Long userId;

    /**
     * 购买的代金券id
     */
    private Long voucherId;   // 消费端扣库存的 where 条件

    /**
     * 支付方式 1：余额支付；2：支付宝；3：微信
     */
    private Integer payType;   // 未使用：秒杀不涉及真实支付

    /**
     * 订单状态，1：未支付；2：已支付；3：已核销；4：已取消；5：退款中；6：已退款；9：库存异常
     */
    private Integer status;   // 未使用：全项目无人读写

    /**
     * 下单时间
     */
    private LocalDateTime createTime;   // 落库时刻，不是 id 里嵌的发号时刻

    /**
     * 支付时间
     */
    private LocalDateTime payTime;   // 未使用

    /**
     * 核销时间
     */
    private LocalDateTime useTime;   // 未使用

    /**
     * 退款时间
     */
    private LocalDateTime refundTime;   // 未使用

    /**
     * 更新时间
     */
    private LocalDateTime updateTime;


}

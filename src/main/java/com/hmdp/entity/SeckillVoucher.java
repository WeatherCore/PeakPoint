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
// SeckillVoucher（秒杀券）—— tb_seckill_voucher 表映射（PO）。
// '秒杀优惠券表，与优惠券是一对一关系'
// 它是 Voucher 的"秒杀开关"：Voucher 存券的静态信息（标题/面额），
// 本表存库存与起止时间；两表靠 voucherId = Voucher.id 一一对应。
// 拆表原因是锁：stock 每成一单就要 UPDATE 一次，单独放到这张小表，
// 行锁就不会连带锁住带 varchar(1024) rules 的券主表。
// [主键用 INPUT] voucherId 直接复用 tb_voucher.id 手工指定，不靠数据库自增，
// 这样两张表的 id 才能严格一致（见 VoucherServiceImpl#addSeckillVoucher）。
// ═══════════════════════════════════════════════════════════════════
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("tb_seckill_voucher")
public class SeckillVoucher implements Serializable {

    private static final long serialVersionUID = 1L;   // 序列化版本号：实体随请求/缓存流转时的兼容标记

    /**
     * 关联的优惠券的id
     */
    @TableId(value = "voucher_id", type = IdType.INPUT)
    private Long voucherId;   // 主键即外键：值 = tb_voucher.id，由应用手工指定

    /**
     * 库存
     */
    private Integer stock;   // 写热点：开抢后在 Redis 扣减，消费端才回写这里 stock=stock-1

    /**
     * 创建时间
     */
    private LocalDateTime createTime;

    /**
     * 生效时间
     */
    private LocalDateTime beginTime;   // 时间窗左边界：checkTimeWindow 判"尚未开始"

    /**
     * 失效时间
     */
    private LocalDateTime endTime;   // 时间窗右边界：判"已结束"

    /**
     * 更新时间
     */
    private LocalDateTime updateTime;

}

// tb_seckill_voucher（券的秒杀信息）
// CREATE TABLE `tb_seckill_voucher`  (
//   `voucher_id` bigint UNSIGNED NOT NULL,  -- 主键！就是 tb_voucher.id
//   `stock` int(8) NOT NULL,                -- 库存
//   `create_time` timestamp,
//   `begin_time` timestamp NOT NULL DEFAULT '0000-00-00 00:00:00',
//   `end_time` timestamp NOT NULL DEFAULT '0000-00-00 00:00:00',
//   `update_time` timestamp,
//   PRIMARY KEY (`voucher_id`)
// ) COMMENT = '秒杀优惠券表，与优惠券是一对一关系'

// 拆表的真正理由：秒杀字段是高频写入的行
//             字段	                        写频率
//     title / rules / pay_value	创建时写一次，之后几乎不动
//             stock	                    每次秒杀都 -1
// 如果 stock 放在 tb_voucher 里，每次扣库存都会更新这一行 → InnoDB 行锁锁住整行 → 同一张券的其他信息（改标题、改状态）全被阻塞，拆开后：
//        tb_voucher            只读为主 → 几乎不锁
//     tb_seckill_voucher   高频 UPDATE → 锁只影响秒杀行
// 这是「热行分离」的典型做法：把高频变化的列拆到独立表
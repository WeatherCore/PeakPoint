package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.io.Serializable;
import java.time.LocalDateTime;


// ═══════════════════════════════════════════════════════════════════
// Voucher（优惠券）—— tb_voucher 表映射（PO），券的"身份证"。
// '秒杀优惠券表，与优惠券是一对一关系'，所以秒杀券的库存和起止时间在 tb_seckill_voucher 表。
// 只存静态信息（标题/面额/规则）；库存与起止时间在 tb_seckill_voucher。
// [三个展示字段] stock/beginTime/endTime 是 @TableField(exist=false)：
// 靠 VoucherMapper.xml 的 LEFT JOIN 从秒杀表带出——用 MP 的 getById() 查时这三个字段是 null。
// [死字段] type（0普通券/1秒杀券）全项目无人读写，SQL 也不按它过滤，
// 所以查店铺券列表时普通券和秒杀券混在一起，前端只能靠字段是否为 null 区分。
// ═══════════════════════════════════════════════════════════════════
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("tb_voucher")
public class Voucher implements Serializable {

    private static final long serialVersionUID = 1L;   // 序列化版本号：实体随请求流转时的兼容标记

    /**
     * 主键
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;   // AUTO 自增：save 后回填，秒杀表直接复用它做主键

    /**
     * 商铺id
     */
    private Long shopId;

    /**
     * 代金券标题
     */
    private String title;

    /**
     * 副标题
     */
    private String subTitle;

    /**
     * 使用规则
     */
    private String rules;

    /**
     * 支付金额
     */
    private Long payValue;   // 单位是分：4750 = 47.5 元

    /**
     * 抵扣金额
     */
    private Long actualValue;   // 单位是分

    /**
     * 优惠券类型
     */
    private Integer type;   // [死字段] 0普通券/1秒杀券，无人读写

    /**
     * 状态
     */
    private Integer status;   // 1上架/2下架/3过期；原注释误写为"类型"

    /**
     * 库存
     */
    @TableField(exist = false)
    private Integer stock;   // 展示字段：LEFT JOIN 秒杀表带出，普通券为 null

    /**
     * 生效时间
     */
    @TableField(exist = false)
    private LocalDateTime beginTime;   // 展示字段

    /**
     * 失效时间
     */
    @TableField(exist = false)
    private LocalDateTime endTime;   // 展示字段

    /**
     * 创建时间
     */
    private LocalDateTime createTime;


    /**
     * 更新时间
     */
    private LocalDateTime updateTime;

}

// tb_voucher（券的静态信息）
// CREATE TABLE `tb_voucher`  (
//   `id` bigint UNSIGNED NOT NULL AUTO_INCREMENT,
//   `shop_id` bigint UNSIGNED NULL,
//   `title` varchar(255) NOT NULL,          -- 标题
//   `sub_title` varchar(255),
//   `rules` varchar(1024),                  -- 使用规则
//   `pay_value` bigint UNSIGNED NOT NULL,   -- 支付金额（分）
//   `actual_value` bigint NOT NULL,         -- 抵扣金额（分）
//   `type` tinyint(1) DEFAULT 0,            -- 0=普通券 1=秒杀券
//   `status` tinyint(1) DEFAULT 1,          -- 1=上架 2=下架 3=过期
//   `create_time` / `update_time`,
//   PRIMARY KEY (`id`)
// )

// 拆表的真正理由：秒杀字段是高频写入的行
//             字段	                        写频率
//     title / rules / pay_value	创建时写一次，之后几乎不动
//             stock	                    每次秒杀都 -1
// 如果 stock 放在 tb_voucher 里，每次扣库存都会更新这一行 → InnoDB 行锁锁住整行 → 同一张券的其他信息（改标题、改状态）全被阻塞，拆开后：
//        tb_voucher            只读为主 → 几乎不锁
//     tb_seckill_voucher   高频 UPDATE → 锁只影响秒杀行
// 这是「热行分离」的典型做法：把高频变化的列拆到独立表中，避免行锁冲突，提升并发性能

// 但代价是：Voucher 实体里有 3 个“假字段”
//     @TableField(exist = false)   // 数据库没这列
//     private Integer stock;

//     @TableField(exist = false)
//     private LocalDateTime beginTime;

//     @TableField(exist = false)
//     private LocalDateTime endTime;
// 这三个字段在数据库里不存在，只在两种场景有值：
//                 场景	                             谁填的
//        新增秒杀券（前端传 JSON）	  从请求体反序列化进来，带着 stock/beginTime/endTime
//     查询券列表（VoucherMapper.xml） 	  LEFT JOIN tb_seckill_voucher 带出来
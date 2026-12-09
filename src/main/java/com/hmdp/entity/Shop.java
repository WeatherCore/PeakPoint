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
// Shop（商铺）—— tb_shop 表映射（PO）。
// 本项目缓存方案的唯一服务对象：/shop/{id} 走 CacheClient 的逻辑过期模板，
// 缓存里存的就是它（外面套一层 RedisData 外壳）。
// x/y 是经纬度，唯一用途是灌进 Redis GEO（shop:geo:{typeId}）做附近检索。
// distance 是展示字段（@TableField(exist=false)）：GEO 查完回填"距我多少米"，不落库。
// ═══════════════════════════════════════════════════════════════════
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("tb_shop")
public class Shop implements Serializable {

    private static final long serialVersionUID = 1L;   // 序列化版本号：实体随请求/缓存流转时的兼容标记

    /**
     * 主键
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 商铺名称
     */
    private String name;

    /**
     * 商铺类型的id
     */
    private Long typeId;

    /**
     * 商铺图片，多个图片以','隔开
     */
    private String images;

    /**
     * 商圈，例如陆家嘴
     */
    private String area;

    /**
     * 地址
     */
    private String address;

    /**
     * 经度
     */
    private Double x;   // x 是经度、y 是纬度，写反了距离全错

    /**
     * 维度
     */
    private Double y;

    /**
     * 均价，取整数
     */
    private Long avgPrice;   // 单位是元（对比 Voucher.payValue 单位是分）

    /**
     * 销量
     */
    private Integer sold;

    /**
     * 评论数量
     */
    private Integer comments;

    /**
     * 评分，1~5分，乘10保存，避免小数
     */
    private Integer score;   // 4.5 分存成 45，用整数避开浮点误差

    /**
     * 营业时间，例如 10:00-22:00
     */
    private String openHours;

    /**
     * 创建时间
     */
    private LocalDateTime createTime;

    /**
     * 更新时间
     */
    private LocalDateTime updateTime;

    /**
     * 距离（展示字段）
     */
    @TableField(exist = false)
    private Double distance;   // GEO 查询回填的"距用户多少米"，数据库无此列
}

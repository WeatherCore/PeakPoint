package com.hmdp.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.experimental.Accessors;

import java.io.Serializable;
import java.time.LocalDateTime;


// ═══════════════════════════════════════════════════════════════════
// ShopType（店铺分类）—— tb_shop_type 表映射（PO）
// 一个 ShopType 对象，对应首页那排分类图标里的一个图标
// 数据只有 10 行且几乎不变，ShopTypeServiceImpl 把整表缓存进 Redis List
// （key 即 shop_type:，每个元素是一条分类的 JSON）。
// sort 决定展示顺序（ORDER BY sort ASC）——测试数据里 sort 值是故意打乱的，
// 按 id 排序会得到和页面不同的顺序。
// [JsonIgnore] 时间字段不进 HTTP 响应，但仍会写进 Redis 缓存（两处序列化器不同）。
// ═══════════════════════════════════════════════════════════════════
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("tb_shop_type")
public class ShopType implements Serializable {

    private static final long serialVersionUID = 1L;   // 序列化版本号：实体随请求/缓存流转时的兼容标记

    /**
     * 主键
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 类型名称
     */
    private String name;

    /**
     * 图标
     */
    private String icon;

    /**
     * 顺序
     */
    private Integer sort;   // 展示排序唯一依据

    /**
     * 创建时间
     */
    @JsonIgnore
    private LocalDateTime createTime;

    /**
     * 更新时间
     */
    @JsonIgnore
    private LocalDateTime updateTime;

}

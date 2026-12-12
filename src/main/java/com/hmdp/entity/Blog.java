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
// Blog（探店笔记）—— tb_blog 表映射（PO）。
// icon/name/isLike 三个 @TableField(exist=false) 是展示字段：数据库无此列，
// 由 Service 查完后回填（作者信息 + 我是否点过赞）。
// liked 存点赞总数（热榜按它排序）；Redis 的 blog:liked:{id} 存点赞名单，二者分工不同。
// ═══════════════════════════════════════════════════════════════════
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("tb_blog")
public class Blog implements Serializable {

    private static final long serialVersionUID = 1L;   // 序列化版本号：实体随请求/缓存流转时的兼容标记

    /**
     * 主键
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;   // AUTO 自增：落库后才有值，Feed 推送与详情跳转都靠它

    /**
     * 商户id
     */
    private Long shopId;

    /**
     * 用户id
     */
    private Long userId;   // 作者：从 ThreadLocal 取，不信任前端传值

    /**
     * 用户图标
     */
    @TableField(exist = false)
    private String icon;   // 展示字段：作者头像，queryBlogUser 回填

    /**
     * 用户姓名
     */
    @TableField(exist = false)
    private String name;   // 展示字段：作者昵称

    /**
     * 是否点赞过了
     */
    @TableField(exist = false)
    private Boolean isLike;   // 展示字段：游客为 null（non_null 序列化时被剔除）

    /**
     * 标题
     */
    private String title;

    /**
     * 探店的照片，最多9张，多张以","隔开
     */
    private String images;   // 存逗号分隔的相对路径，前端拆分后逐张展示

    /**
     * 探店的文字描述
     */
    private String content;

    /**
     * 点赞数量
     */
    private Integer liked;   // 点赞总数：setSql("liked=liked+1") 原子增减，热榜排序依据

    /**
     * 评论数量
     */
    private Integer comments;   // 评论功能未实现，当前无人维护

    /**
     * 创建时间
     */
    private LocalDateTime createTime;

    /**
     * 更新时间
     */
    private LocalDateTime updateTime;


}

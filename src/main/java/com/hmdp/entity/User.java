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
// User（用户）—— tb_user 表映射（PO），一个手机号一行。
// phone 上有唯一索引，这是"验证码登录 = 查不到就现场注册"能成立的地基。
// 注意：登录后存进 Redis 的是脱敏版 UserDTO（只有 id/nickName/icon），不是本类——
// 密码等敏感字段绝不进缓存。password 当前未启用（验证码登录不校验它）。
// 低频展示资料（城市/简介/粉丝数）在扩展表 UserInfo，本类保持精简。
// ═══════════════════════════════════════════════════════════════════
@Data
@EqualsAndHashCode(callSuper = false)
@Accessors(chain = true)
@TableName("tb_user")
public class User implements Serializable {

    private static final long serialVersionUID = 1L;   // 序列化版本号：实体随请求/缓存流转时的兼容标记

    /**
     * 主键
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 手机号码
     */
    private String phone;

    /**
     * 密码，加密存储
     */
    private String password;   // 未启用：验证码登录不校验它

    /**
     * 昵称，默认是随机字符
     */
    private String nickName;   // 隐式注册时生成为 user_ + 随机串

    /**
     * 用户头像
     */
    private String icon = "";   // 默认空串而非 null，避免写 Redis Hash 时被跳过

    /**
     * 创建时间
     */
    private LocalDateTime createTime;

    /**
     * 更新时间
     */
    private LocalDateTime updateTime;


}

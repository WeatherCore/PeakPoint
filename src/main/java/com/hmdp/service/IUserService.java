package com.hmdp.service;

// ═══════════════════════════════════════════════════════════════════
// IUserService（用户服务接口）—— 登录体系与签到的四份契约。
// [参数注] sendCode/login 仍保留 HttpSession 形参：项目从 Session 方案演进到
// Redis 方案的历史痕迹，实现里已不再使用 session。
// ═══════════════════════════════════════════════════════════════════
import com.baomidou.mybatisplus.extension.service.IService;
import com.hmdp.dto.LoginFormDTO;
import com.hmdp.dto.Result;
import com.hmdp.entity.User;

import javax.servlet.http.HttpSession;

public interface IUserService extends IService<User> {

    // sendCode（发验证码）：生成 6 位码存 Redis 2 分钟
    Result sendCode(String phone, HttpSession session);

    // login（登录）：校验码 → 查/建用户 → token 会话写 Redis
    Result login(LoginFormDTO loginForm, HttpSession session);

    // sign（签到）：BitMap 按天置位
    Result sign();

    // signCount（计算连续签到的数目）：BITFIELD + 位运算统计
    Result signCount();
}

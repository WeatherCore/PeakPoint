package com.hmdp.controller;

// ═══════════════════════════════════════════════════════════════════
// UserController（ 用户模块的接口层 ）—— 登录/登出/用户信息/签到四组端点的"前台收单员"。
// 负责接收前端 HTTP 请求、参数绑定、调用 Service、返回统一 Result。
// 它是前端和我们前面 UserServiceImpl、拦截器整套登录体系的入口
// 全部方法一行转发给 IUserService：Controller 只解析参数、不写业务。
// 端点一览：
//   POST /user/code         发送验证码（白名单：游客可访问）
//   POST /user/login        登录/注册（白名单）
//   POST /user/logout       登出（需登录）
//   GET  /user/me           查询"我是谁"（需登录，从 ThreadLocal 直接取）
//   GET  /user/info/{id}    用户详情页信息（需登录）
//   GET  /user/{id}         用户精简信息（需登录）
//   POST /user/sign         每日签到（需登录）
//   GET  /user/sign/count   连续签到天数（需登录）
// 白名单的配置位置见 config/MvcConfig.java —— 两端必须保持一致。
// [登录体系分工] 登录在 UserServiceImpl，会话续期在 RefreshTokenInterceptor，
// 当前用户容器在 UserHolder —— 三处合起来才是完整登录方案。
// ═══════════════════════════════════════════════════════════════════
import cn.hutool.core.bean.BeanUtil;
import com.hmdp.dto.LoginFormDTO;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.User;
import com.hmdp.entity.UserInfo;
import com.hmdp.service.IUserInfoService;
import com.hmdp.service.IUserService;
import com.hmdp.utils.UserHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;
import javax.servlet.http.HttpSession;

@Slf4j
@RestController            // = @Controller + @ResponseBody 作用：这个类里面所有接口返回值自动序列化为 JSON
@RequestMapping("/user")   // 类级路径前缀：本 Controller 里所有接口地址都以 /user 开头
public class UserController {

    @Resource
    private IUserService userService;
    // 用户服务：登录/验证码/签到的真正实现者，就是刚才精读的 UserServiceImpl

    @Resource
    private IUserInfoService userInfoService;
    // 用户详情服务：info 端点的实现者

    /**
     * 发送手机验证码
     */
    // sendCode（发验证码）：登录第一步——生成并存储验证码，白名单端点
    @PostMapping("/code")
    public Result sendCode(@RequestParam("phone") String phone, HttpSession session) {
        return userService.sendCode(phone,session);   // 纯转发：正则校验与 Redis 存储都在 Service
    }

    /**
     * 登录功能
     * @param loginForm 登录参数，包含手机号、验证码；或者手机号、密码
     */
    // login（登录）：登录第二步——校验码+发 token，白名单端点；session 参数是历史遗留（会话已迁 Redis，不再用它）
    @PostMapping("/login")
    public Result login(@RequestBody LoginFormDTO loginForm, HttpSession session){
        return userService.login(loginForm,session);   // 纯转发：校验/注册/token 生成全在 Service
    }

    /**
     * 登出功能
     * @return 无
     */
    // logout（登出）：清理 ThreadLocal——注意 Redis 会话并未删除（token 仍有效到自然过期），
    // 完整登出应由前端丢弃 token + 服务端 DEL 会话 key 两步构成，这里只做了第一步
    @PostMapping("/logout")
    public Result logout(){
        UserHolder.removeUser();   // 只清 ThreadLocal：本请求后续代码不再"看得到"用户
        return Result.ok();   // [已知边界] Redis 会话未删：完整登出还需前端丢 token / 服务端 DEL key
    }

    // me（我是谁）：最轻的端点——直接从 ThreadLocal 拿当前用户回传，连数据库都不查
    @GetMapping("/me")
    public Result me(){
        UserDTO user = UserHolder.getUser();   // 会话随取随用：RefreshTokenInterceptor 已装好，具体分析在下面
        return Result.ok(user);   // 零查询端点：高频"我是谁"请求的最快实现
    }

    // info（用户详情）：查询扩展资料（城市/简介/粉丝数等 tb_user_info 表）
    @GetMapping("/info/{id}")
    public Result info(@PathVariable("id") Long userId){
        // 查询详情
        UserInfo info = userInfoService.getById(userId);   // 主键直查：user_id 即主键
        if (info == null) {
            // 没有详情，应该是第一次查看详情
            // [约定] 无详情行不算错误：返回空 data，前端展示默认资料页
            return Result.ok();
        }
        info.setCreateTime(null);   // 时间戳字段置 null：配合 jackson non_null 配置从响应中剔除（响应瘦身）
        info.setUpdateTime(null);
        // 返回
        return Result.ok(info);   // 详情对象直传：字段即页面展示项
    }

    // queryUserById（用户精简信息）：只回脱敏 DTO——点赞榜/评论区展示其他用户时用
    @GetMapping("/{id}")
    public Result queryUserById(@PathVariable("id") Long userId){
        //查询详情
        User user = userService.getById(userId);   // 查完整 User 实体（含敏感字段）
        if(user==null){
            // 用户不存在也返回 ok：前端拿到 null data 自行处理（约定优于报错）
            return Result.ok();
        }
        // 实体→DTO：脱敏转换，password/phone 等字段不会出现在响应里
        UserDTO userDTO = BeanUtil.copyProperties(user, UserDTO.class);
        return Result.ok(userDTO);   // 只回三个展示字段：点赞榜/评论区的用户卡片够用
    }

    /**
     * 签到功能
     * @return
     */
    // sign（签到）：BitMap 置位——今天点一个位，幂等可重复调
    @PostMapping("/sign")
    public Result sign(){
        return userService.sign();   // 纯转发：拼 key 与 SETBIT 在 Service
    }

    /**
     * 统计连续签到
     * @return
     */
    // signCount（连续签到）：BITFIELD + 位运算——从今天往回数连续签到的天数
    @GetMapping("/sign/count")
    public Result signCount(){
        return userService.signCount();   // 纯转发：位运算逻辑在 Service
    }
}

// 请求 GET /user/me 到达 Tomcat
//     │
//     ├─ 分配一条线程 thread-N（可能是复用的）
//     │
//     ├─【第 1 步】DispatcherServlet 开始处理，先执行拦截器 preHandle
//     │      RefreshTokenInterceptor.preHandle()   ← order=0，拦 "/**"
//     │         ├─ 读请求头 authorization
//     │         ├─ 拿 token 去 Redis 查 Hash
//     │         ├─ BeanUtil.fillBeanWithMap → UserDTO
//     │         └─ UserHolder.saveUser(userDTO)     ★★★ save 就发生在这里！
//     │
//     ├─【第 2 步】LoginInterceptor.preHandle()     ← order=1
//     │         └─ if (UserHolder.getUser() == null) return false;  ← 它先 get 了一次
//     │
//     ├─【第 3 步】UserController.me()  ← 你看到的代码在这里
//     │         └─ UserHolder.getUser()   ← 此时柜子里早就有东西了
//     │
//     └─【第 4 步】RefreshTokenInterceptor.afterCompletion()
//               └─ UserHolder.removeUser()   ← 请求结束才清
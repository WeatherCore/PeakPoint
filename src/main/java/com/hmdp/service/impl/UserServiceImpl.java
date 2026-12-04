package com.hmdp.service.impl;

// ═══════════════════════════════════════════════════════════════════
// UserServiceImpl（用户服务）—— 登录会话与 BitMap 签到两大机制的落地处。
// 职责一【 发送验证码、验证码登录（自动注册） 】：
//   → 发码（存 Redis 2 分钟）→ 校验码 → 查用户（不存在自动注册）
//   → 生成随机 token → 用户信息转 Hash 写 Redis（30 分钟滑动续期）。
//   为什么用 token+Redis 而不是 Session？多实例部署 Session 不共享，Redis 谁都能读。
// 职责二【 每日签到、统计连续签到天数 】：每月一个 key，"第几天签到"= 置位第 day-1 位；
//   连续签到 = 取出位图数字后从最低位往回数连续的 1（位运算）。
// 配套阅读：interceptor/RefreshTokenInterceptor.java（会话续期）、utils/UserHolder.java（当前用户）。
// ═══════════════════════════════════════════════════════════════════
import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.bean.copier.CopyOptions;
import cn.hutool.core.lang.UUID;
import cn.hutool.core.util.RandomUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.LoginFormDTO;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.User;
import com.hmdp.mapper.UserMapper;
import com.hmdp.service.IUserService;
import com.hmdp.utils.*;
import lombok.extern.slf4j.Slf4j;

import org.springframework.data.redis.connection.BitFieldSubCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import javax.servlet.http.HttpSession;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.hmdp.utils.RedisConstants.USER_SIGN_KEY;

// 1. `extends ServiceImpl<UserMapper, User>`：MyBatis-Plus 的基础 CRUD 实现类
//    - 泛型 1：Mapper 接口 UserMapper
//    - 泛型 2：实体 User（对应 user 表）
//    - 继承之后，自带 `save()`、`getById()`、`query()` 等方法，不用自己写基础 SQL
// 2. `implements IUserService`：实现业务接口，规范方法定义
@Service
@Slf4j
public class UserServiceImpl extends ServiceImpl<UserMapper, User> implements IUserService {

    // 注入 Redis 客户端，验证码、token、签到 BitMap 全部操作 Redis
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    /**
     * 发送验证码
     * @param phone
     * @param session
     * @return
     */
    // sendCode（发送验证码）：登录流程第 1 步——生成 6 位码存 Redis，2 分钟内有效
    @Override
    public Result sendCode(String phone, HttpSession session) {

        // 1.校验手机号
        // 正则前置校验：垃圾请求在碰 Redis 之前就被挡下（防脏数据）
        if(RegexUtils.isPhoneInvalid(phone)) {
            // 2.不符合，返回错误
            return Result.fail("手机号格式错误");
        }

        // 3.符合，生成验证码
        // hutool 随机 6 位纯数字：一次性凭证，猜中概率百万分之一且有 2 分钟时限
        String code = RandomUtil.randomNumbers(6);

        // 4.保存验证码到redis
        // key = login:code:138xxxx1234，value：6 位验证码，
        // TTL 2 分钟：过期即作废，且同一手机号重发会覆盖旧码
        stringRedisTemplate.opsForValue().set(RedisConstants.LOGIN_CODE_KEY + phone, code, 2, TimeUnit.MINUTES);
        
        // 面试点：为什么验证码放 Redis？
        // 1. 支持分布式集群、多服务器共享数据（最核心）
        //    Session 绑定单台服务器内存，集群不做 session 共享方案就会校验失败；Redis 独立，所有服务节点读取同一份验证码。
        // 2. 适配前后端分离
        //    前后端分离项目一般不用 Cookie，用自定义 token，Session 依赖 Cookie 传递 sessionId，不好用；Redis 可以自定义 key，前端随便传唯一标识
        // 3. 自带过期时间，非常适合验证码
        //    验证码本来就有时效（比如 120 秒），Redis 可以直接设置 `expire`，到期自动删除，不用我们手动清理过期验证码。
        // 4. 性能高
        //    Redis 是内存数据库，读写速度快，验证码属于高频临时数据，很适合放缓存。
        // 5. 服务器重启不丢失验证码
        //    Session 存在服务器内存，服务重启后全部清空；Redis 数据持久化（可选），服务重启验证码还在

        // 5.发送验证码
        // 未接真实短信服务商，验证码打日志模拟 —— 生产环境应替换为短信网关调用
        log.info("短信验证码发送成功：{}",code);

        // 发码成功：验证码内容不回传前端（防接口直接泄露），只看日志
        return Result.ok();   
    }


    /**
     * 登录
     * @param loginForm
     * @param session
     * @return
     */
    // login（登录）：流程第 2 步——校验码 → 查/建用户 → 发 token → 会话写 Redis
    @Override
    public Result login(LoginFormDTO loginForm, HttpSession session) {

        // 拿到前端传的手机号、验证码
        String code = loginForm.getCode();
        String phone = loginForm.getPhone();

        // 1.校验手机号
        // 与发码同样的正则校验：两次校验防的是不同请求（发码和登录可能来自不同请求体）
        if (RegexUtils.isPhoneInvalid(phone)) {
            //2.不符合，返回错误
            return Result.fail("手机号格式错误");
        }

        // 3.校验验证码
        // 从 Redis 取出发码时存的码：以服务端存储为准，客户端提交的只能拿来比对
        String cacheCode = stringRedisTemplate.opsForValue().get(RedisConstants.LOGIN_CODE_KEY + phone);

        // null=码已过期或从未发送；不等 = 填错了——两种情况都不放行
        if (cacheCode == null || !cacheCode.equals(code)) {
            return Result.fail("验证码不一致，请重新输入");
        }

        // 4.一致，根据手机号查询用户
        // MyBatis-Plus 链式查询：SELECT * FROM tb_user WHERE phone=?
        User user = query().eq("phone", phone).one();

        // 5.判断用户是否存在
        if (user == null) {
            // 查无此人 = 新手机号首次登录，验证码登录天然"注册即登录"：手机号没注册过就现场建号（隐式注册）
            user = createUserWithPhone(phone);
        }

        // 7.存在 保存到redis

        // 7.1 生成个token作为登陆令牌
        // UUID 生成一串唯一字符串作为 token，`true`代表去掉横杠，更简洁：
        // 会话凭证本身无业务含义，泄露了删 key 即可强制下线
        String token = UUID.randomUUID().toString(true);

        // 7.2 将user对象转为Hash存储
        // 实体 User → UserDTO，只保留 id/nickName/icon 三个脱敏字段（UserDTO）：密码等敏感信息绝不进 Redis
        UserDTO userDTO = BeanUtil.copyProperties(user, UserDTO.class);

        // 再转成 Map 才能写 Redis Hash；FieldValueEditor 把所有值转字符串（Hash 的 value 必须 是 String），
        // IgnoreNullValue 跳过空字段（icon 为空串的存量用户也能正常存）
        Map<String, Object> map = BeanUtil.beanToMap(userDTO, new HashMap<>(),
                CopyOptions.create()
                        .setIgnoreNullValue(true) // 值为null的字段不放入map
                        .setFieldValueEditor((fieldName, fieldValue) -> fieldValue.toString()));

        // 7.3 存储
        // 拼接 tokenKey：login:token:uuid字符串：
        // 拦截器 RefreshTokenInterceptor 凭请求头里的 token 反查这个 Hash 还原用户
        String tokenKey = RedisConstants.LOGIN_USER_KEY + token;

        // 把 map 存入 Redis Hash 结构，field 就是属性名，value 字符串
        stringRedisTemplate.opsForHash().putAll(tokenKey, map);

        // 设置过期时间 30 分钟，滑动过期窗口，后续 Refresh 拦截器每次请求都会刷新这个过期时间
        stringRedisTemplate.expire(tokenKey, 30, TimeUnit.MINUTES);

        // 8.返回token
        // 前端必须保存 token 并在后续每次请求放请求头 authorization —— 会话的"钥匙"从此交给客户端保管
        return Result.ok(token);
    }
    
    // 【整条链路闭环在这里串起来】
    // 前端拿到 token → 后续所有请求头带上 token → RefreshTokenInterceptor 读取 token、查这个 Hash、转 UserDTO、放入 UserHolder → LoginInterceptor 校验放行

    // sign（用户今日签到）：SETBIT 置位——一个月一张位图，今天是第几天就点亮第几位
    // 前置知识：Redis BitMap，本质就是一串二进制 0/1，一个 bit 代表一天签到状态，1 = 已签到，0 = 未签到，极度省内存！
    @Override
    public Result sign() {

        // 1.获取当前登录用户
        Long userId = UserHolder.getUser().getId();

        // 2.获取日期
        LocalDateTime now = LocalDateTime.now();

        // 3.拼接key
        // 后缀只取年月（:yyyyMM）：每个用户每月一个独立 key，位图长度最多 31 位
        String keySuffix = now.format(DateTimeFormatter.ofPattern(":yyyyMM"));
        // key 格式：sign:userId:202611：用户+月份唯一确定一张位图
        String key = USER_SIGN_KEY + userId + keySuffix; 
        
        // 4.获取今天是这个月的第几天，比如 11 号 → 下标是 10，`dayOfMonth-1`，因为 bit 下标从 0 开始
        int dayOfMonth = now.getDayOfMonth();

        // 5.写入redis setbit key offset 1
        // `setBit(key, 下标, true)`：把对应 bit 位置为 1，代表今日签到成功
        stringRedisTemplate.opsForValue().setBit(key, dayOfMonth - 1, true);
        // 优点：一个月最多 31bit，不到 4 字节，百万用户签到，内存消耗极低
        
        // 6.返回结果
        // 幂等操作：重复签到只是重写同一个位，结果不变
        return Result.ok();
    }

    // signCount（连续签到统计）：
    // 基于 Redis BitMap，从今天往前，连续签到多少天，一旦遇到一天没签到（bit=0）直接停止
    // BITFIELD 取出位图数字，位运算从今天往回数连续 1 的个数
    @Override
    public Result signCount() {

        // 1.获取当前登录用户
        Long userId = UserHolder.getUser().getId();

        // 2.获取日期
        LocalDateTime now = LocalDateTime.now();

        // 3.拼接key
        // 与 sign() 完全相同的拼键规则：读的就是签到时写的那张位图
        String keySuffix = now.format(DateTimeFormatter.ofPattern(":yyyyMM"));
        String key = USER_SIGN_KEY + userId + keySuffix;
        
        // 4.获取今天是这个月的第几天
        int dayOfMonth = now.getDayOfMonth();

        // 5.获取本月截止今天为止所有的签到记录，返回的是一个十进制的数字
        // 取出从bit0开始，一共dayOfMonth个bit，转为无符号Long数字
        List<Long> result = stringRedisTemplate.opsForValue()
                .bitField(key, BitFieldSubCommands.create()
                        .get(BitFieldSubCommands.BitFieldType.unsigned(dayOfMonth))
                        .valueAt(0));

        // BITFIELD 整体无返回：key 从未写入过（本月没签到过）：连续签到 0 天
        if (result == null || result.isEmpty()) {
            return Result.ok(0);
        }
        
        // 取第一个（也是唯一一个）BITFIELD GET 的结果：本月位图的十进制值
        Long num = result.get(0);
          
        // 位图数字为 0：本月一个位都没点亮过，同样返回 0
        if (num == 0 || num == null) {
            return Result.ok(0);
        }
        
        // 6.循坏遍历
        int count=0;   // 连续签到计数器：从今天往回数
        while (true) { // 位运算循环：每次剥一个最低位，直到碰见 0（断签处）为止
            //让这个数字与1做与运算，得到数字的最后一个bit位，判断这个bit是否为0
            // 最低位 = 今天（最后写入的位）：为 0 说明今天没签，连续就此断掉
            if ((num & 1) == 0) {
                //如果为0，未签到
                break;
            } else {
                //如果不为0，已签到，计算器+1
                count++; // 最低位是 1：连续天数 +1
                //把数字右移一位，抛弃最后一个bit位，继续下一个bit位
                num >>>= 1; // 无符号右移：把"昨天"挪到最低位继续检查——循环直到碰见 0 为止
            }
        }
        
        // count 即"从今天起连续签到了几天"：0 也是合法答案
        return Result.ok(count);   
    }

    // createUserWithPhone（隐式自动创建用户）：
    // 验证码登录时查无此人 → 现场建号，用户全程无感知
    private User createUserWithPhone(String phone) {

        // 最小可用用户：只填手机号，其余字段让用户后续自己补充
        User user = new User();
        user.setPhone(phone);

        // 昵称随机生成（user_ + 10 位随机串）：注册流程不打断用户去填资料，昵称后续可改
        user.setNickName(SystemConstants.USER_NICK_NAME_PREFIX + RandomUtil.randomString(10));

        // 保存
        // 落库：MyBatis-Plus save，主键 IdType.AUTO 由数据库自增生成
        save(user);

        return user;
    }
    
}

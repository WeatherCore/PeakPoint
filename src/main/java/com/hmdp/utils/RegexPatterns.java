package com.hmdp.utils;

// ═══════════════════════════════════════════════════════════════════
// RegexPatterns（正则常量）—— 表单校验的"法典"：四个正则集中声明。
// [设计意图] 正则不散落在业务代码里：改校验规则只动这一处；
// abstract 修饰防实例化——纯常量容器类的标准写法。
// [调用方] RegexUtils 封装语义（isXxxInvalid），本类只管模式本身。
// ═══════════════════════════════════════════════════════════════════
public abstract class RegexPatterns {

    /**
     * 手机号正则
     */
    // 三大运营商号段白名单：13x/14x/15x/16x/17x/18x/19x 的细分段逐一枚举
    public static final String PHONE_REGEX = "^1([38][0-9]|4[579]|5[0-3,5-9]|6[6]|7[0135678]|9[89])\\d{8}$";

    /**
     * 邮箱正则
     */
    // 经典 RFC 简化版：本地部分@域名（至少一个点分段）——够用即可，不追求完整 RFC 5322
    public static final String EMAIL_REGEX = "^[a-zA-Z0-9_-]+@[a-zA-Z0-9_-]+(\\.[a-zA-Z0-9_-]+)+$";

    /**
     * 密码正则。4~32位的字母、数字、下划线
     */
    // \w = [a-zA-Z0-9_]：密码登录流程未启用，随 PasswordEncoder 一起备用
    public static final String PASSWORD_REGEX = "^\\w{4,32}$";
    
    /**
     * 验证码正则, 6位数字或字母
     */
    // 与 RandomUtil.randomNumbers(6) 生成的纯数字吻合（字母是宽松兼容）
    public static final String VERIFY_CODE_REGEX = "^[a-zA-Z\\d]{6}$";

}

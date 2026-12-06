package com.hmdp.utils;

import cn.hutool.core.util.StrUtil;

// ═══════════════════════════════════════════════════════════════════
// RegexUtils（正则校验工具）—— 表单入参的第一道闸门。
// 三个 isXxxInvalid 方法 + 一个私有 mismatch 基座：语义统一为
// "true = 无效（校验不通过）"——调用方 if(isInvalid) 即拒绝，读起来顺。
// 正则本体在 RegexPatterns（同包常量类）。
// ═══════════════════════════════════════════════════════════════════
public class RegexUtils {

    /**
     * 是否是无效手机格式
     * @param phone 要校验的手机号
     * @return true:符合，false：不符合
     */
    // isPhoneInvalid（手机号校验）：发码/登录第一步都会调——垃圾输入不进 Redis 不进 DB
    public static boolean isPhoneInvalid(String phone) {
        return mismatch(phone, RegexPatterns.PHONE_REGEX); // 委托基座：true=手机号无效
    }
    
    /**
     * 是否是无效邮箱格式
     * @param email 要校验的邮箱
     * @return true:符合，false：不符合
     */
    // isEmailInvalid（邮箱校验）：本项目登录流程未使用，预留
    public static boolean isEmailInvalid(String email){
        return mismatch(email, RegexPatterns.EMAIL_REGEX);   // 委托基座：true=邮箱无效
    }

    /**
     * 是否是无效验证码格式
     * @param code 要校验的验证码
     * @return true:符合，false：不符合
     */
    // isCodeInvalid（验证码格式校验）：6 位数字或字母——登录流程未调用（服务端只比对存储值），预留
    public static boolean isCodeInvalid(String code){
        return mismatch(code, RegexPatterns.VERIFY_CODE_REGEX);   // 委托基座：true=验证码格式无效
    }

    // mismatch（校验基座）：空串直接判无效（null-safe），再走正则全串匹配
    // [设计点] 语义统一为 "true=无效" ：调用方 if(isXxxInvalid) 即拒绝，避免双重否定
    private static boolean mismatch(String str, String regex) {
        
        // null/空串/纯空白：一律视为无效 —— 防御第一层
        if (StrUtil.isBlank(str)) {
            return true;
        }
        
        // matches 是全串匹配：正则无需 ^$ 锚点也等价
        return !str.matches(regex);   
    }
}

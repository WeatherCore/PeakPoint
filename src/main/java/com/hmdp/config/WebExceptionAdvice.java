package com.hmdp.config;

import com.hmdp.dto.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

// ═══════════════════════════════════════════════════════════════════
// WebExceptionAdvice（全局异常兜底）—— 所有 Controller 抛出的未捕获异常
// 最终都落到这里，统一转成 Result.fail("服务器异常") 返回。
// 价值：① 堆栈、SQL、内部路径绝不随响应泄露给前端；② 前端只需处理一种
// 错误形态（success=false）；③ 异常细节进日志供后端排查。
// [注意] HTTP 状态码仍是 200：本项目约定"业务失败看 success 字段"，
// 网关与前端据此区分"系统错误"与"业务失败"。
// ═══════════════════════════════════════════════════════════════════
@Slf4j
@RestControllerAdvice
public class WebExceptionAdvice {
    // handleRuntimeException（运行时异常兜底）：Actuator 之外的任何 RuntimeException 都被这里拦下
    // [生效机制] @RestControllerAdvice = 全局生效 + 响应体直接返回（无视图解析）
    // [覆盖范围] NPE/IllegalState/自定义 RuntimeException 全命中；受检异常若被包成 RuntimeException 同样命中
    @ExceptionHandler(RuntimeException.class)
    public Result handleRuntimeException(RuntimeException e) {
        log.error(e.toString(), e);                  // 完整堆栈进服务端日志：排查问题的唯一线索
        return Result.fail("服务器异常");   // 对外只说"服务器异常"：话术统一，不暴露内部细节
    }
}

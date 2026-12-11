package com.hmdp.controller;

// ═══════════════════════════════════════════════════════════════════
// VoucherOrderController（秒杀订单接口层）—— 全项目最核心链路的入口。
// 唯一端点 POST /voucher-order/seckill/{id}：一行业务转发，
// 时间窗→Lua 资格校验→发 MQ 的完整链路在 VoucherOrderServiceImpl。
// 请求需要登录（不在 MvcConfig 白名单内）：未登录先被 LoginInterceptor 401。
// [为什么这么薄] 下单入口的每毫秒都在压测火力点上：参数解析外的任何逻辑
// 放这里都是吞吐损耗——薄控制器是高并发接口的纪律。
// ═══════════════════════════════════════════════════════════════════
import com.hmdp.dto.Result;
import com.hmdp.service.IVoucherOrderService;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

@RestController
@RequestMapping("/voucher-order")   // 类级前缀：/voucher-order
public class VoucherOrderController {
    
    @Resource
    private IVoucherOrderService voucherOrderService;   // 秒杀订单服务：资格校验+异步落库的编排者

    // [登录约束] 本类不在 MvcConfig 白名单：未登录请求在 LoginInterceptor 就被 401 挡下，
    // 秒杀接口天然要求登录态——UserHolder.getUser() 在 Service 里才敢直接取
    // [压测入口] JMeter 线程组带不同 token 打本端点：验证超卖与一人一单的实验场
    // [吞吐预期] 同步校验（Redis+Lua）毫秒级返回，数据库压力全部转移给 MQ 消费端

    // seckillVoucher（秒杀下单）：路径参数 {id} 即优惠券 id——REST 风格把资源动作放进 URL
    // [响应语义] 成功返回 orderId 只是"排队凭证"：订单真正落库由 MQ 消费端异步完成
    @PostMapping("seckill/{id}")
    public Result seckillVoucher(@PathVariable("id") Long voucherId) {
        return voucherOrderService.seckillVoucher(voucherId);   // 纯转发：三段式链路全在 Service
    }
}

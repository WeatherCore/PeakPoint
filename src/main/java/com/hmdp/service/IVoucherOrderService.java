package com.hmdp.service;

// ═══════════════════════════════════════════════════════════════════
// IVoucherOrderService（秒杀订单服务接口）—— 单契约 seckillVoucher：
// 秒杀资格校验 + 异步下单的总入口（实现类是全项目最核心文件）。
// ═══════════════════════════════════════════════════════════════════
import com.hmdp.dto.Result;
import com.hmdp.entity.VoucherOrder;
import com.baomidou.mybatisplus.extension.service.IService;


public interface IVoucherOrderService extends IService<VoucherOrder> {

    // seckillVoucher（秒杀下单）：返回码 0/1/2/-1 翻译成 Result；通过则发 MQ
    Result seckillVoucher(Long voucherId);
}

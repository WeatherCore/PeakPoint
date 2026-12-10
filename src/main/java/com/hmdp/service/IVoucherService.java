package com.hmdp.service;

// ═══════════════════════════════════════════════════════════════════
// IVoucherService（优惠券服务接口）—— 两契约：店铺券列表查询 / 新增秒杀券。
// [两表关系] tb_voucher（券基础信息）与 tb_seckill_voucher（秒杀信息）一对一；
// 普通券只有前一张表记录，秒杀券两张都有 + Redis 库存预热
// ═══════════════════════════════════════════════════════════════════
import com.hmdp.dto.Result;
import com.hmdp.entity.Voucher;
import com.baomidou.mybatisplus.extension.service.IService;


public interface IVoucherService extends IService<Voucher> {

    // queryVoucherOfShop（店铺券列表）：LEFT JOIN 秒杀表带库存（SQL 在 Mapper XML）
    Result queryVoucherOfShop(Long shopId);

    // addSeckillVoucher（新增秒杀券）：双表落库 + Redis 库存预热（@Transactional 见实现）
    void addSeckillVoucher(Voucher voucher);
}

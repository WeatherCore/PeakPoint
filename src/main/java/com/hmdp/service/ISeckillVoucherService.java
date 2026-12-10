package com.hmdp.service;

// ═══════════════════════════════════════════════════════════════════
// ISeckillVoucherService（秒杀券服务接口）—— 空契约：CRUD 全部继承自 IService。
// 消费端扣库存（update 链）、预热（list）、时间窗校验（getById）都用的继承方法。
// 还满心期待秒杀业务的高级实现，结果没有——这接口就空空如也。
// ═══════════════════════════════════════════════════════════════════
import com.hmdp.entity.SeckillVoucher;
import com.baomidou.mybatisplus.extension.service.IService;


public interface ISeckillVoucherService extends IService<SeckillVoucher> {

}

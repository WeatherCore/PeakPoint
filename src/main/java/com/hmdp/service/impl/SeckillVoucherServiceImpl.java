package com.hmdp.service.impl;

// ═══════════════════════════════════════════════════════════════════
// SeckillVoucherServiceImpl（秒杀券服务实现）—— 空壳但绝非无用。
// 继承 ServiceImpl 白嫖全套 CRUD/条件构造（getById/list/update 链），
// 秒杀链路的消费端正是靠它的 update() 做 stock>0 条件扣减、
// 靠 list() 做启动预热、靠 getById() 做时间窗校验——没有一行自有代码，
// 却是链路里被调用最多的 Bean 之一。这就是 MyBatis-Plus 的威力。
// ═══════════════════════════════════════════════════════════════════
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.mapper.SeckillVoucherMapper;
import com.hmdp.service.ISeckillVoucherService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.stereotype.Service;

@Service
public class SeckillVoucherServiceImpl extends ServiceImpl<SeckillVoucherMapper, SeckillVoucher> implements ISeckillVoucherService {

}

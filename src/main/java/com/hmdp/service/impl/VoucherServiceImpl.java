package com.hmdp.service.impl;

// ═══════════════════════════════════════════════════════════════════
// VoucherServiceImpl（优惠券服务）—— 秒杀链路的"发令枪"所在。
// 两个方法：
//   queryVoucherOfShop：查店铺券列表（LEFT JOIN 秒杀表带库存，SQL 在 XML）；
//   addSeckillVoucher：新增秒杀券——@Transactional 双表落库 + Redis 库存预热，
//     三步同生共死：券表、秒杀表、Redis 预热必须原子完成，
//     这是秒杀开抢前的最后一道工序（弹药上膛）。
// ═══════════════════════════════════════════════════════════════════
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.dto.Result;
import com.hmdp.entity.Voucher;
import com.hmdp.mapper.VoucherMapper;
import com.hmdp.entity.SeckillVoucher;
import com.hmdp.service.ISeckillVoucherService;
import com.hmdp.service.IVoucherService;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.util.List;

import static com.hmdp.utils.RedisConstants.SECKILL_STOCK_KEY;

@Service
// [类级定位] 优惠券是"秒杀的前置管理"：本类把券数据备齐（DB 双表 + Redis 预热），
// 真正的开抢在 VoucherOrderServiceImpl——两类各司其职
public class VoucherServiceImpl extends ServiceImpl<VoucherMapper, Voucher> implements IVoucherService {

    @Resource
    private ISeckillVoucherService seckillVoucherService;   // 秒杀券服务：双表落库的另一半（tb_seckill_voucher）

    @Resource
    private StringRedisTemplate stringRedisTemplate;   // Redis 客户端：库存预热写入

    // queryVoucherOfShop（查店铺券列表）：详情页"优惠券"栏数据源——普通券与秒杀券一并返回
    // 前端按 stock 是否为 null 区分展示形态
    @Override
    public Result queryVoucherOfShop(Long shopId) {
        
        // 走手写 SQL（VoucherMapper.xml）
        //  [数据量级] 每店券数通常 <10：单条 JOIN 查询毫秒级，无需走缓存
        List<Voucher> vouchers = getBaseMapper().queryVoucherOfShop(shopId);

        // 返回结果
        return Result.ok(vouchers);
    }

    // addSeckillVoucher（新增秒杀券）：发令枪按下——三步原子操作，任一失败整体回滚
    //  [事务范围] 只覆盖两张 MySQL 表；Redis 预热失败不会回滚 DB（见下方注释的边界说明）
    @Override
    @Transactional
    public void addSeckillVoucher(Voucher voucher) {

        // 保存优惠券
        // 第一步：券基础信息落 tb_voucher——save 后自增 id 回填到 voucher 对象
        //  [回填细节] MP save 内部 insert 后把数据库生成的 id set 回实体：下一步才能引用
        this.save(voucher);

        // 保存秒杀信息
        // 第二步：秒杀专有字段组装落 tb_seckill_voucher——主键=券 id（IdType.INPUT 手工指定）
        SeckillVoucher seckillVoucher = new SeckillVoucher();
        seckillVoucher.setVoucherId(voucher.getId());   // 与 tb_voucher 一对一：直接复用刚生成的券 id
        seckillVoucher.setStock(voucher.getStock());   // 库存：秒杀的核心字段，前端 JSON 里传入
        seckillVoucher.setBeginTime(voucher.getBeginTime());   // 开抢时间：时间窗校验用
        seckillVoucher.setEndTime(voucher.getEndTime()); // 截止时间：时间窗校验用
        
        // 第二步落库完成：此时 DB 双表已一致
        seckillVoucherService.save(seckillVoucher);
         
        // 第三步：库存预热进 Redis（key=seckill:stock:{券id}）—— 
        // 这个 key 是 seckill.lua 要读的 ———— Lua 秒杀的"弹药"上膛；
        //     → SET seckill:stock:10 "100"
        //  [边界说明] Redis 写入失败不触发 DB 回滚（@Transactional 管不到 Redis）：
        //  兜底靠 VoucherOrderServiceImpl 的 @PostConstruct 预热（setIfAbsent 补齐缺失 key）
        stringRedisTemplate.opsForValue().set(SECKILL_STOCK_KEY +voucher.getId(),voucher.getStock().toString());
    }
}

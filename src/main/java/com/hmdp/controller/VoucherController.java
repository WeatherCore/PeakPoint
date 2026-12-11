package com.hmdp.controller;


// ═══════════════════════════════════════════════════════════════════
// VoucherController（优惠券接口层）—— 券管理三端点，全部白名单（游客可浏览）。
//   POST /voucher               新增普通券（无库存/时间概念）
//   POST /voucher/seckill       新增秒杀券（双表落库 + Redis 预热）
//   GET  /voucher/list/{shopId} 查店铺的券列表（LEFT JOIN 秒杀表）
// 新增秒杀券是管理员姿态：秒杀链路的"发令枪"在这里按下。
// [契约说明] Voucher 实体的 stock/beginTime/endTime 是 @TableField(exist=false)
// 展示字段——新增秒杀券时前端把秒杀参数也塞进同一个 JSON，Service 拆开落两张表。
// ═══════════════════════════════════════════════════════════════════
import com.hmdp.dto.Result;
import com.hmdp.entity.Voucher;
import com.hmdp.service.IVoucherService;
import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;

@RestController
@RequestMapping("/voucher")   // 类级前缀：/voucher（整组在白名单）
public class VoucherController {

    @Resource
    private IVoucherService voucherService;   // 优惠券服务：双表落库与 Redis 预热在实现类

    /**
     * 新增普通券
     * @param voucher 优惠券信息
     * @return 优惠券id
     */
    // addVoucher（新增普通券）：只落 tb_voucher 一张表——没有秒杀字段也没有 Redis 预热
    @PostMapping
    public Result addVoucher(@RequestBody Voucher voucher) {
        // 普通券：仅保存基础优惠券信息，不写秒杀表和 Redis 库存
        voucherService.save(voucher);   // MP save：AUTO 自增 id 回填
        return Result.ok(voucher.getId());   // 普通券无秒杀语义：不需要预热任何 Redis 数据
    }

    /**
     * 新增秒杀券
     * @param voucher 优惠券信息，包含秒杀信息
     * @return 优惠券id
     */
    // addSeckillVoucher（新增秒杀券）：核心发令枪——调 Service 的 @Transactional 双表落库，
    // 同时把库存写进 seckill:stock:{id}（Lua 秒杀的"弹药"从这里上膛）
    @PostMapping("seckill")
    public Result addSeckillVoucher(@RequestBody Voucher voucher) {
        // 转发：双表+预热三步在 Service
        voucherService.addSeckillVoucher(voucher);   
        return Result.ok(voucher.getId());   // 秒杀券 id 返回：压测脚本拿它拼秒杀 URL
    }

    /**
     * 查询店铺的优惠券列表
     * @param shopId 店铺id
     * @return 优惠券列表
     */
    // queryVoucherOfShop（店铺券列表）：详情页"优惠券"栏——SQL 在 VoucherMapper.xml（LEFT JOIN 秒杀表带库存）
    @GetMapping("/list/{shopId}")
    public Result queryVoucherOfShop(@PathVariable("shopId") Long shopId) {
        // 转发：手写 SQL 在 Mapper XML
       return voucherService.queryVoucherOfShop(shopId);   
    }
}
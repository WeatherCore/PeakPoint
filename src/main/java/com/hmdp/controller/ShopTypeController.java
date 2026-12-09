package com.hmdp.controller;


// ═══════════════════════════════════════════════════════════════════
// ShopTypeController（店铺分类接口层）—— 
// 单端点：GET /shop-type/list。
// 白名单端点：首页分类栏游客可见；分类几乎不变，走 Redis List 缓存。
// 业务实现在 ShopTypeServiceImpl。
// [前端联动] 分类 id 与 /shop/of/type 的 typeId、GEO key 的后缀一一对应，
// 本端点是店铺浏览体系的"目录页"。
// ═══════════════════════════════════════════════════════════════════
import com.hmdp.dto.Result;
import com.hmdp.service.IShopTypeService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;

@RestController
@RequestMapping("/shop-type")   // 类级前缀：/shop-type（白名单）
public class ShopTypeController {

    @Resource
    private IShopTypeService typeService; // 分类服务：List 缓存的实现者
    
    // queryTypeList（分类列表）
    @GetMapping("list") 
    public Result queryTypeList() {

        // 转发：List 缓存读写全在 Service
        return typeService.querySort();   
    }
}


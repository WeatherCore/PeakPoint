package com.hmdp.service;

// ═══════════════════════════════════════════════════════════════════
// IShopTypeService（店铺分类服务接口）—— 单契约 querySort：List 缓存的分类列表。
// [命名注] querySort 名字源自排序字段 sort：按 sort 升序展示分类栏
// ═══════════════════════════════════════════════════════════════════
import com.hmdp.dto.Result;
import com.hmdp.entity.ShopType;
import com.baomidou.mybatisplus.extension.service.IService;


public interface IShopTypeService extends IService<ShopType> {

    // querySort（分类列表）：缓存命中返回 List 拆包结果；未命中查库回填
    // [返回形态] data 永远是 List<ShopType>：前端渲染分类栏无需判别类型
    Result querySort();
}
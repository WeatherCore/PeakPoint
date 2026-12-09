package com.hmdp.service.impl;

import cn.hutool.json.JSONUtil;
import com.hmdp.dto.Result;
import com.hmdp.entity.ShopType;
import com.hmdp.mapper.ShopTypeMapper;
import com.hmdp.service.IShopTypeService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.RedisConstants;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.util.List;
import java.util.stream.Collectors;

// ═══════════════════════════════════════════════════════════════════
// ShopTypeServiceImpl（店铺分类服务）—— 给前端首页的“分类图标栏”提供数据
//  🍜美食   🎤KTV   💇丽人·美发   🏋健身   💆按摩   💅美睫·美甲 ...
//  List 结构缓存的最简示范：
//   分类数据量小、几乎不变、首页必查——整表缓存的教科书场景。
//   缓存形态：List 每个元素是一条分类 JSON（区别于整表一个 String 的旧版），
//   好处是可按序追加、可局部更新；无 TTL（数据静态，改动时手动 DEL）。
// [注意] 当前实现只写不清：分类表变更后需手动删 shop_type: 才能刷新缓存。
// ═══════════════════════════════════════════════════════════════════
@Service
public class ShopTypeServiceImpl extends ServiceImpl<ShopTypeMapper, ShopType> implements IShopTypeService {

    @Resource
    private StringRedisTemplate stringRedisTemplate;   // Redis 客户端：分类 List 缓存的读写

    // querySort（店铺分类列表）：List 结构缓存——整表数据少且几乎不变，适合整体缓存
    @Override
    public Result querySort() {

        // range() 等价于 LRANGE 0 -1：取 List<String> 全部元素（每个元素是一条分类的 JSON）
        List<String> shopTypeJson = stringRedisTemplate.opsForList().range(RedisConstants.SHOP_TYPE_KEY, 0, -1);
        
        // 缓存命中：List 非空即有缓存
        if (!shopTypeJson.isEmpty()) {

            // 逐条反序列化回对象直接返回 —— 首页分类栏的高频请求全被这里挡下
            List<ShopType> shopTypes = shopTypeJson.stream() // List<String> → Stream<String>
                    .map(shopType -> JSONUtil.toBean(shopType, ShopType.class)) // 逐条把 JSON 字符串转成 ShopType 对象：List 存的是 N 条独立 JSON
                    .collect(Collectors.toList()); // 收集回 List<ShopType>

            // 顺序即 RPUSH 时的顺序（sort 升序），无需再排
            return Result.ok(shopTypes);
        }
        
        // 缓存未命中：MyBatis-Plus 链式查询回源数据库，按 sort 字段升序（分类栏展示顺序）
        List<ShopType> shopTypes = query().orderByAsc("sort").list();

        // 数据库也空：数据问题，报错
        if (shopTypes.isEmpty()) {
            // 返回失败（分类表空属于数据问题）
            return Result.fail("没有分类数据");
        }
        
        // 逐条 RPUSH 写回缓存：List 的顺序 = 查询结果的顺序，下次直接按此顺序返回
        for (ShopType shopType : shopTypes) {
            // 单条序列化：一条分类一个 JSON 串
            String json = JSONUtil.toJsonStr(shopType);
            // RPUSH 追加到列表尾部：保序写入
            stringRedisTemplate.opsForList().rightPush(RedisConstants.SHOP_TYPE_KEY, json);
        }
        
        // 第一次请求返回 DB 结果：同时缓存已预热完毕
        return Result.ok(shopTypes);   
    }
}

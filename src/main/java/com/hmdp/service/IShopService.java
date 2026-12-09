package com.hmdp.service;

// ═══════════════════════════════════════════════════════════════════
// IShopService（商铺服务接口）—— 商铺三契约：缓存详情/先库后删更新/GEO 分页。
// [缓存细节隐藏] 契约只表达业务意图；穿透/击穿/重建全在 CacheClient——接口零污染。
// ═══════════════════════════════════════════════════════════════════
import com.hmdp.dto.Result;
import com.hmdp.entity.Shop;
import com.baomidou.mybatisplus.extension.service.IService;


public interface IShopService extends IService<Shop> {
    
    // queryById（店铺详情）：逻辑过期缓存方案落地；throws 是互斥锁旧版的历史遗留
    Result queryById(Long id) throws InterruptedException;

    // update（更新店铺）：Cache Aside 先库后删 + @Transactional（见实现类）
    Result update(Shop shop);

    // queryShopByType（类型分页）：x/y 为空走 DB 分页，否则走 GEO 距离排序
    Result queryShopByType(Integer typeId, Integer current, Double x, Double y);
}

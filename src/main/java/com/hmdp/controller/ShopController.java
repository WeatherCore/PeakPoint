package com.hmdp.controller;


// ═══════════════════════════════════════════════════════════════════
// ShopController（商铺接口层）—— 店铺浏览三端点，全部白名单（游客可逛）。
//   GET  /shop/{id}      店铺详情（走逻辑过期缓存）
//   POST /shop           新增店铺（管理员姿态，教学项目未做权限控制）
//   PUT  /shop           更新店铺（Cache Aside 先库后删）
//   GET  /shop/of/type   按类型分页（支持可选坐标：带坐标走 GEO 距离排序）
//   GET  /shop/of/name   按名称模糊分页
// 业务实现在 ShopServiceImpl。
// ═══════════════════════════════════════════════════════════════════
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.dto.Result;
import com.hmdp.entity.Shop;
import com.hmdp.service.IShopService;
import com.hmdp.utils.SystemConstants;
import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;

@RestController
@RequestMapping("/shop")   // 类级前缀：/shop（整组在 MvcConfig 白名单里）
public class ShopController {

    @Resource
    public IShopService shopService;   // 商铺服务：缓存查询/更新/GEO 的实现者

    /**
     * 根据id查询商铺信息
     *
     * @param id 商铺id
     * @return 商铺详情数据
     */
    // queryShopById（店铺详情）：详情页最高频请求——整条链路走逻辑过期缓存
    @GetMapping("/{id}")
    public Result queryShopById(@PathVariable("id") Long id) throws InterruptedException {
        // 这里是功能缺陷。明明就是查询店铺详情，却走的缓存穿透
        return shopService.queryById(id);   // 转发：缓存套路在 CacheClient，本类不碰 Redis
    }

    /**
     * 新增商铺信息
     * @param shop 商铺数据
     * @return 商铺id
     */
    // saveShop（新增店铺）：直接 save + 回传自增 id——新店不在缓存里，首次查询也不预热（非热点）
    @PostMapping
    public Result saveShop(@RequestBody Shop shop) {
        // 写入数据库
        shopService.save(shop);   // MP save：id 由数据库 AUTO 自增回填到实体
        // 返回店铺id
        return Result.ok(shop.getId());   // 前端拿 id 可立即跳详情页
    }

    /**
     * 更新商铺信息
     * @param shop 商铺数据
     * @return 无
     */
    // updateShop（更新店铺）：转发给 Service 的 @Transactional update——先库后删缓存
    @PutMapping
    public Result updateShop(@RequestBody Shop shop) {
        // 纯转发：事务+删缓存的顺序逻辑在 Service
        return shopService.update(shop);   
    }

    /**
     * 根据商铺类型分页查询商铺信息
     * @param typeId 商铺类型
     * @param current 页码
     * @return 商铺列表
     */
    // queryShopByType（类型分页）：x/y 两个可选参数决定走 DB 分页还是 GEO 距离排序——同一接口双路径
    @GetMapping("/of/type")
    public Result queryShopByType(
            @RequestParam("typeId") Integer typeId,
            @RequestParam(value = "current", defaultValue = "1") Integer current,
            @RequestParam(value = "x",required = false) Double x,
            @RequestParam(value = "y",required = false) Double y
    ){
        return shopService.queryShopByType(typeId,current,x,y);   // 转发：双路径分流在 Service
    }

    /**
     * 根据商铺名称关键字分页查询商铺信息
     * @param name 商铺名称关键字
     * @param current 页码
     * @return 商铺列表
     */
    // queryShopByName（名称模糊搜索）：LIKE 模糊匹配 + 分页——Controller 直接用 MP 查询（无复杂业务）
    @GetMapping("/of/name")
    public Result queryShopByName(
            @RequestParam(value = "name", required = false) String name,
            @RequestParam(value = "current", defaultValue = "1") Integer current
    ) {
        // 根据类型分页查询
        // like(condition, ...)：name 为空时条件自动消失（MP 动态 SQL），传空即查全部分页
        Page<Shop> page = shopService.query()
                .like(StrUtil.isNotBlank(name), "name", name)
                .page(new Page<>(current, SystemConstants.MAX_PAGE_SIZE));
        // 返回数据
        return Result.ok(page.getRecords());
    }
}

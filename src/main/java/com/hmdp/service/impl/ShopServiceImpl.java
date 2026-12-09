package com.hmdp.service.impl;
// ═══════════════════════════════════════════════════════════════════
// ShopServiceImpl（商铺服务）—— 缓存方案与 GEO 检索的业务落地点：
//   queryById：委托 CacheClient 逻辑过期模板（本类只出"回源函数"）；
//   saveShop2Redis：热点预热入口（逻辑过期方案的前置条件）；
//   update：Cache Aside 先库后删 + @Transactional；
//   queryShopByType：双路径——无坐标走 MySQL 分页，带坐标走 Redis GEO 距离排序。
// ═══════════════════════════════════════════════════════════════════
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.dto.Result;
import com.hmdp.entity.Shop;
import com.hmdp.mapper.ShopMapper;
import com.hmdp.service.IShopService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.utils.CacheClient;
import com.hmdp.utils.RedisData;
import com.hmdp.utils.SystemConstants;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.domain.geo.GeoReference;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import javax.annotation.PostConstruct;

import static com.hmdp.utils.RedisConstants.*;

@Slf4j
@Service
public class ShopServiceImpl extends ServiceImpl<ShopMapper, Shop> implements IShopService {

    // ② 预热条数：只把最活跃的前 N 家灌进 Redis，其余留给穿透模板
    private static final int HOT_SHOP_LIMIT = 10;

    // [类级依赖说明] stringRedisTemplate 只服务 GEO 查询与删缓存；缓存读写全走 CacheClient——职责不重复

    @Resource
    private StringRedisTemplate stringRedisTemplate;   // Redis 客户端：GEO 查询、删缓存用它

    @Resource
    private CacheClient cacheClient; // 缓存工具箱：queryById 走它的逻辑过期模板
    
    @Resource
    private TransactionTemplate transactionTemplate;   // 编程式事务模板：Spring Boot 已自动注册，直接注入即可

    // ───────────────────────── 详情查询（逻辑过期缓存） ─────────────────────────
    // queryById 只出"回源函数"，缓存套路全在 CacheClient；saveShop2Redis 是热点预热入口

    @Override
    // queryById（店铺详情）：按缓存值的结构做冷热分流
    // [冷热判定] isHotShop 嗅探 cache:shop:{id} 里装的是信封还是裸 JSON——不引入外部热点集合
    // [为什么要分流] 逻辑过期模板未命中直接返回 null（前提是已预热）；穿透模板未命中会查库并回填
    // [两个模板共用前缀] 结构判定保证"读到什么结构就交给哪个模板"，不会出现拿裸 JSON 拆信封的 NPE
    public Result queryById(Long id) {

        // 三元分流：
        //   true = 缓存里是信封（预热过的热点）→ 逻辑过期模板（永不删 key + 异步重建，防击穿）
        //   false = key 不存在 / 空值标记 / 裸 JSON（冷数据）→ 穿透模板（未命中查库 + 空值缓存，防穿透）
        // 两个分支的六个参数完全一致，唯一差别是调用哪个模板——分流依据全在 isHotShop 里
        Shop shop = isHotShop(id)
                ? cacheClient.queryWithLogicalExpire(CACHE_SHOP_KEY, id, Shop.class,
                        this::getById, CACHE_SHOP_TTL, TimeUnit.MINUTES)
                : cacheClient.queryWithPassThrough(CACHE_SHOP_KEY, id, Shop.class,
                        this::getById, CACHE_SHOP_TTL, TimeUnit.MINUTES);

        // 只有"确实查不到"才报不存在：穿透模板：库里也没有这条记录（同时写了 "" 空值标记，2min 内不再查库）
        if (shop == null) {
            return Result.fail("店铺不存在！");
        }

        // 能走到这里说明 shop 非 null，三种情况都可能：
        //   ① 缓存新鲜（未逻辑过期）—— 99% 的请求走这条，数据是最新的
        //   ② 缓存已逻辑过期且本次抢到锁 —— 已提交异步重建，本次返回旧值
        //   ③ 缓存已逻辑过期但没抢到锁 —— 别人在重建，本次返回旧值
        //   4.在数据库里面找到了
        // 无论哪种，调用方拿到都是"非空的正确结构"，无需区分
        return Result.ok(shop);
    }

    /**
     * 判定是否为热点：看缓存里存的是不是 RedisData 信封。
     *   信封 {"data":{...},"expireTime":...} → 预热过，是热点
     *   裸 JSON / 空值标记 "" / key 不存在 → 冷数据
     */
    private boolean isHotShop(Long id) {

        // 主动读一次缓存值：判定依据是"值的结构"，不是"id 在不在某个集合里"
        String json = stringRedisTemplate.opsForValue().get(CACHE_SHOP_KEY + id);

        // null（key 不存在）和 ""（穿透模板写的空值标记）都属于"不是信封" → 冷数据
        // 注意用 isBlank 而不是 == null：空字符串也要落进这个分支
        if (StrUtil.isBlank(json)) {
            return false;
        }

        // 值是 RedisData 信封（含 expireTime 字段）→ 预热过 → 是热点
        // [前提] Shop 实体没有 expireTime 字段，所以裸 JSON 不会被误判
        // [注意] 若将来重命名 RedisData.expireTime，这里会静默失效——信封被当成裸 JSON 交给穿透模板，
        // toBean 出一个全 null 的 Shop（Hutool 不抛异常），改字段名时记得同步这一行
        return json.contains("\"expireTime\"");
    }

    // saveShop2Redis（缓存预热）：把店铺数据包上逻辑过期时间写入 Redis——逻辑过期方案的前置条件
    public void saveShop2Redis(Long id, Long expireSeconds) {

        // 1.从 MySQL 查出这条店铺的“当前真相”，作为要缓存的原料，因为要“缓存预热”就必须先有原始数据，而原始数据的唯一来源是 MySQL。Redis 里原本可能是空的，正需要把它填上
        // 它是 MyBatis-Plus 提供的通用方法，不是上面那个 queryById()，长得太像了
        //  生成 SELECT ... FROM tb_shop WHERE id = ?，直接查询 MySQL
        Shop shop = getById(id);

        // 2.封装成进 RedisData 逻辑过期：expireTime + data 两字段
        RedisData redisData = new RedisData();
        redisData.setData(shop);
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(expireSeconds));

        // 3.写入Redis
        // 不带 TTL 永久写入：key 的生死由业务逻辑管理，不由 Redis 过期机制管理
        //  [与 update 的配合] 管理员改店后调用 update 删缓存，下次查询触发重建——
        //  预热是一次性的，长期保鲜靠 update 删除 + 查询重建的循环
        //  [调用时机建议] 应用启动/压测前批量执行：遍历热点店 id 逐个预热
        stringRedisTemplate.opsForValue().set(CACHE_SHOP_KEY + id, JSONUtil.toJsonStr(redisData));
    }
    
    /**
     * 启动预热：把前 N 家店铺包成 RedisData 信封写入 Redis。
     *  - 这 N 家 → isHotShop 嗅探到信封 → 走逻辑过期（防击穿）
     *  - 其余店铺 → 未被预热 → 走穿透模板（未命中查库 + 空值缓存）
     */
    @PostConstruct
    public void preloadHotShops() {
        // 按 id 升序取前 N 家（教学项目用 id 代表"首页推荐位"）
        List<Shop> hotShops = query().orderByAsc("id").last("limit " + HOT_SHOP_LIMIT).list();

        if (hotShops == null || hotShops.isEmpty()) {
            log.info("店铺缓存预热完成，数据库中没有店铺数据");
            return;
        }

        for (Shop shop : hotShops) {
            // saveShop2Redis 第二个参数是【秒】，CACHE_SHOP_TTL 是【分钟】，要乘 60
            saveShop2Redis(shop.getId(), CACHE_SHOP_TTL * 60);
        }
        log.info("店铺缓存预热完成，共 {} 家（其余店铺走穿透模板）", hotShops.size());
        
    }


    // update（更新店铺）：Cache Aside 先库后删，但事务边界必须收窄到"只包数据库操作"
    //   [为什么不用 @Transactional] 事务提交发生在方法返回之后，方法体内的 delete 会落在
    //      "库未提交、缓存已删"的窗口里——并发读此时读到旧值并写回，逻辑过期 key 永不物理过期，
    //      脏数据要活满 30 分钟（D-002）。用 TransactionTemplate 把提交时机提前到 delete 之前。
    // [为什么选删不选改] 并发写时"改缓存"可能旧值覆盖新值（乱序），"删"是幂等的——下次读自然重建
    // [与 listener 风格一致] SeckillVoucherListener 同样用 TransactionTemplate，写路径风格统一
    @Override
    @Transactional
    public Result update(Shop shop) {

        // 从请求体取主键：决定更新哪一行与删哪把缓存
        Long id = shop.getId();
        
        // 参数防御：没有 id 的更新请求直接拒绝，毕竟无 id 也无从更新
        if (id == null) {
            return Result.fail("店铺id不能为空");
        }
        
        // 1.先修改数据库
        // 事务只包数据库操作：execute 返回时 COMMIT 已经完成
        // 若这里抛异常 → 事务回滚 → 缓存不动（数据没变，缓存也不该动，这是正确的）
        // 执行到这里返回后，库里已经是新值，后面的 delete 才安全
        transactionTemplate.execute(status -> {
            updateById(shop); // MP updateById：只更新非 null 字段（部分更新友好）
            return null;
        });

        // 2.删除缓存
        //  事务已提交，再删缓存：此刻并发读若 miss 并回查，拿到的是新值，缓存重建时也是新值
        stringRedisTemplate.delete(CACHE_SHOP_KEY + id);
        // 下次查询触发重建，保证最终一致

        return Result.ok();
    }

    // queryShopByType（按类型查店铺）：无坐标走 MySQL 分页；带经纬度坐标走 Redis GEO 按距离排序，
    //  两路径对前端透明——同一接口按参数自动分流：
    //              场景	             前端传什么	   走哪条路	       排序方式
    //   用户在“美食”分类页随便逛逛	       不传 x/y    MySQL 分页	默认顺序（id 升序）
    //  用户点了“附近”按钮（已授权定位）	传 x/y	    Redis GEO	  距离由近到远
    @Override
    public Result queryShopByType(Integer typeId, Integer current, Double x, Double y) {

        // 无坐标 = 普通浏览场景，不按距离排序，走 MySQL 分页
        if (x == null || y == null) {

            // 普通分页路径：按类型过滤 + MP 物理分页（分页插件已注册）
            // query() 是 MyBatis-Plus ServiceImpl 提供的链式条件构造器入口（返回 QueryChainWrapper<Shop>）
            Page<Shop> page = query()               // ① 开始构造
                    .eq("type_id", typeId)          // ② 加条件：WHERE type_id = ?
                    .page(new Page<>(current, SystemConstants.DEFAULT_PAGE_SIZE));       // ③ 分页：LIMIT (current-1)*5, 5

            // 直接返回 DB 结果：无缓存（分类页是首页高频入口：分页结果的缓存 key 组合太多（typeId × current = N×M），性价比低）
            //  代码只返回 page.getRecords()，丢弃了 total。
            //  后果：前端无法知道总页数，只能通过“本页返回少于 5 条”判断到底了。这是分页语义不完整
            return Result.ok(page.getRecords());
        }

        // 有坐标 = 附近店铺场景，按距离排序，走 Redis GEO 分页

        // Redis GEO 是独立的索引结构，不支持页码语义，换算成"跳过前 from 条、取到 end 条"的区间
        int from = (current - 1) * SystemConstants.DEFAULT_PAGE_SIZE; // 本页起始下标（跳过数）
        int end = current * SystemConstants.DEFAULT_PAGE_SIZE; // 本页末尾下标（GEO limit 取前 N 条）
        // 当前页=3、PAGE_SIZE=5 时：from=10、end=15，含义：从第 10 条开始，取到第 15 条（即第 11~15 条）

        // key=shop:geo:{typeId}：按类型分组存坐标，同类型店铺才互相排序
        String key = SHOP_GEO_KEY + typeId;

        // 3.查询redis，按照距离排序，分页，GEOSEARCH：以 (x,y) 为圆心，5000（米）为半径，结果带距离、取前 end 条
        //  [数据来源] GEO member=shopId、坐标来自 tb_shop.x/y——由测试类一次性 GEOADD 灌入
        GeoResults<RedisGeoCommands.GeoLocation<String>> results = stringRedisTemplate.opsForGeo().search(
                key,                                 // 按类型分组用
                GeoReference.fromCoordinate(x, y),   // 圆心 = 用户当前坐标
                new Distance(5000),                  // 半径 5000（默认米）：只搜附近 5 公里
                RedisGeoCommands.GeoSearchCommandArgs.newGeoSearchArgs().includeDistance().limit(end)    // 带上距离值 + 最多返回 end 条
        );

        // key 不存在（该类型从未导入 GEO）→ Redis 返回空 → Spring 包成空 GeoResults
        if (results.getContent().isEmpty()) {
            // GEO 查询空结果：该类型附近无店铺
            return Result.ok(Collections.emptyList());
        }
        
        // 4.解析出id
        List<GeoResult<RedisGeoCommands.GeoLocation<String>>> list = results.getContent(); // 全部命中（按距离升序）
        if (list.size() <= from) { // 总命中不够跳过的条数 = 请求的页码超出范围
            // 命中数不足一页（如第 5 页但半径内只有 3 家店）：返回空页
            return Result.ok(Collections.emptyList());
        }
        List<Long> ids = new ArrayList<>(list.size());
        Map<String, Distance> distanceMap = new HashMap<>(list.size()); // shopId→距离：回查 DB 后按 id 找回距离
        // skip(from)：手写分页——GEO 结果按距离升序，跳过前几页的条数即当前页
        list.stream().skip(from).forEach(result -> { // 只处理当前页区间的条目
            // member 存的是 shopId 字符串：还原成 Long
            String shopIdStr = result.getContent().getName();
            ids.add(Long.valueOf(shopIdStr)); // 收集 id：供下方 IN 回查
            // 距离随手存下：最后回填到 Shop.distance 展示字段
            distanceMap.put(shopIdStr, result.getDistance()); // 距离按 shopId 记账
        });
        // 5.根据id查询shop
        // [保序关键笔] IN 回查 + ORDER BY FIELD：还原"距离由近到远"的排序，距离近的店排前面
        // [为什么 MySQL 打乱序] WHERE id IN 的返回顺序由存储引擎决定，与传入顺序无关
        String idStr = StrUtil.join(",", ids);
        List<Shop> shops = query()
                .in("id", ids).last("order by field(id," + idStr + ")").list(); // FIELD 保序：GEO 的距离排序在这里复活
        for (Shop shop : shops) { // 逐店回填距离展示字段
            // 回填距离（米）：前端直接展示"距离您 850m"
            shop.setDistance(distanceMap.get(shop.getId().toString()).getValue()); // 从 GEO 结果里找回这条店的距离
        }
        
        // 6.返回
        return Result.ok(shops); // 完整店铺 + 距离，按由近到远排序
    }
    // 为什么不用一套逻辑？
    // - MySQL 没有地理索引（本项目没装 PostGIS/MySQL 8.0 的 SPATIAL 索引）
    // - 用 MySQL 算距离要写 ST_Distance_Sphere(point1, point2)，无法走索引，全表扫描
    // - Redis GEO 底层是 ZSet + GeoHash，GEOSEARCH 是 O(N+log M)，天然适合“附近的人/店”
}

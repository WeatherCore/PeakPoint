package com.hmdp.service.impl;

// ═══════════════════════════════════════════════════════════════════
// BlogServiceImpl（探店笔记服务）—— 社交互动三件套的落地处：
//   ① 点赞系统：ZSet 记"谁在何时点赞"（member=用户id，score=时间戳）——
//      点赞/取消双状态切换、点赞榜 Top5 都查这一个 key；
//   ② Feed 推模式：发笔记时把笔记 id 推进每个粉丝的 ZSet 收件箱
//      （feed:{粉丝id}，score=发布时间戳），粉丝读自己的收件箱即可；
//   ③ 滚动分页：收件箱用 max（上次最小时间戳）+ offset（同时间戳偏移）做游标，
//      解决"新笔记插入导致页码错位"的经典问题。
// 辅助方法：作者信息填充（单条/批量防 N+1）、点赞状态标记（isLike 回显）。
// ═══════════════════════════════════════════════════════════════════// ═══════════════════════════════════════════════════════════════════
// BlogServiceImpl（探店笔记服务）—— 社交互动三件套的落地处：
//   ① 点赞系统：ZSet 记"谁在何时点赞"（member=用户id，score=时间戳）——
//      点赞/取消双状态切换、点赞榜 Top5 都查这一个 key；
//   ② Feed 推模式：发笔记时把笔记 id 推进每个粉丝的 ZSet 收件箱
//      （feed:{粉丝id}，score=发布时间戳），粉丝读自己的收件箱即可；
//   ③ 滚动分页：收件箱用 max（上次最小时间戳）+ offset（同时间戳偏移）做游标，
//      解决"新笔记插入导致页码错位"的经典问题。
// 辅助方法：作者信息填充（单条/批量防 N+1）、点赞状态标记（isLike 回显）。
// ═══════════════════════════════════════════════════════════════════
import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.dto.Result;
import com.hmdp.dto.ScrollResult;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.Blog;
import com.hmdp.entity.Follow;
import com.hmdp.entity.User;
import com.hmdp.mapper.BlogMapper;
import com.hmdp.service.IBlogService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.service.IFollowService;
import com.hmdp.service.IUserService;
import com.hmdp.utils.RedisConstants;
import com.hmdp.utils.SystemConstants;
import com.hmdp.utils.UserHolder;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import static com.hmdp.utils.RedisConstants.BLOG_LIKED_KEY;
import static com.hmdp.utils.RedisConstants.FEED_KEY;


@Service
public class BlogServiceImpl extends ServiceImpl<BlogMapper, Blog> implements IBlogService {

    // ───────────────────────── 依赖注入区 ─────────────────────────
    // 三个协作对象：userService 补作者信息、followService 找粉丝收件人、
    // stringRedisTemplate 承担点赞 ZSet 与 Feed 收件箱的全部读写
    @Resource
    private IUserService userService;   // 用户服务：查作者信息（昵称/头像）

    @Resource
    private IFollowService followService;   // 关注服务：发笔记时查作者的所有粉丝（推模式收件人列表）

    @Resource
    private StringRedisTemplate stringRedisTemplate;   // Redis 客户端：点赞 ZSet 与 Feed 收件箱全经它

    // ───────────────────────── 热榜查询 ─────────────────────────
    // 数据库 liked 列排序 + 批量补作者 + 标记点赞状态，三步拼装首页热榜
    @Override
    // queryHotBlog（热门笔记分页）：按点赞数倒序取一页，再补作者信息与"我是否点过赞"
    // [为什么按 liked 排] 首页热榜是"点赞数"语义；tb_blog.liked 列由点赞操作维护，直接 ORDER BY 即可
    public Result queryHotBlog(Integer current) {
        // 根据用户查询
        // ORDER BY liked DESC LIMIT 页容量（MAX_PAGE_SIZE=10）：热榜 = 点赞数排序
        Page<Blog> page = query()
                .orderByDesc("liked")
                .page(new Page<>(current, SystemConstants.MAX_PAGE_SIZE));
        // 获取当前页数据
        List<Blog> records = page.getRecords();
        if (records == null || records.isEmpty()) {   // 空页快速返回：省掉作者与点赞两次批量查询
            // 空页直接返回空列表：不做后续查询
            return Result.ok(Collections.emptyList());
        }
        // 批量查询作者信息，避免逐条查询造成的 N+1 问题
        // 一条 IN 查询拿齐本页所有作者：N 条笔记只发 1 次用户查询（N+1 的反面教材在 queryBlogUser 单条版）
        batchQueryBlogUser(records);
        records.forEach(this::isBlogLiked);   // 逐条标记"当前用户是否点过赞"：前端据此渲染红心
        return Result.ok(records);   // 热榜数据齐活：列表 + 作者 + 点赞状态三合一
    }

    // ───────────────────────── 点赞系统 ─────────────────────────
    // 状态判断（ZSCORE）→ 计数增减（DB 原子自增减）→ ZSet 同步（zadd/zrem）
    // 榜单查询：ZRANGE 取最早点赞的 5 人，FIELD 保序回查 MySQL
    @Override
    // updateLike（点赞/取消点赞）：查 ZSet 判断当前状态 → 数据库计数±1 + ZSet 增删（两步都做才算成功）
    // [双写一致性] 无事务包裹：库成功但 Redis 失败会有短暂不一致——教学取舍，生产需对账兜底
    public Result updateLike(Long id){
        //1.获取当前用户
        Long userId = UserHolder.getUser().getId();
        //2.判断当前用户有没有点赞
        // ZSet score 查询：member=用户id——有 score = 点过赞，null = 没点过，这就是状态开关
        String key=BLOG_LIKED_KEY+id;
        Double score = stringRedisTemplate.opsForZSet().score(key, userId.toString());   // ZSCORE：O(1) 查某人分数，null 即未点赞
        if(score==null) {   // null = ZSet 里没有此人 = 未点赞状态，走点赞分支
            //3.如果未点赞，可以点赞
            //3.1.数据库点赞数+1
            // setSql 直接拼 liked=liked+1：让数据库原子自增，而不是读出内存再加回（防并发丢更新）
            boolean isSuccess = update().setSql("liked=liked+1").eq("id", id).update();
            //3.2.保存用户到redis的set集合  zadd key value score
            // [顺序约定] 只有数据库加成功才写 ZSet：缓存跟随数据库，方向一致（先库后缓存）
            if(isSuccess){
                // zadd：member=用户id，score=当前时间戳——点赞榜按"点赞时间"排序就靠它
                stringRedisTemplate.opsForZSet().add(key,userId.toString(),System.currentTimeMillis());
            }
        }else {
            //4.如果已经点赞，取消点赞
            //4.1.数据库点赞数-1
            // 对称操作：计数 -1 同样走数据库原子自减
            boolean isSuccess = update().setSql("liked=liked-1").eq("id", id).update();
            if(isSuccess) {   // 库减成功才动缓存：与点赞分支同样的顺序约定                //4.2.将用户从set集合中移除
                // zrem 移除成员：下次再点就是"未点赞"状态，可无限次切换
                stringRedisTemplate.opsForZSet().remove(key,userId.toString());
            }
        }
        return Result.ok();   // 统一返回成功：重复点/重复取消都收敛到同一终态（幂等）

    }

    @Override
    // queryBlogLikes（点赞榜 Top5）：按点赞时间先后取最早点的前 5 人——"手速榜"
    // [数据形态] 榜单 = ZSet 天然主场：score 排序 + 下标区间取值一步到位
    public Result queryBlogLikes(Long id) {
        //1.查询top5的点赞用户
        // zrange 0..4：score（时间戳）升序前 5 名 = 最早点赞的 5 个人
        String key=BLOG_LIKED_KEY+id;
        Set<String> top5 = stringRedisTemplate.opsForZSet().range(key, 0, 4);   // 升序下标 0~4：最早点赞的 5 个 member
        if(top5==null||top5.isEmpty()){   // 没人点过赞：榜单为空
            // 还没人点赞：返回空列表
            return Result.ok(Collections.emptyList());
        }
        //2.解析出其中的id
        // member 存的是字符串形式的用户 id：转回 Long 列表
        List<Long> ids = top5.stream().map(Long::valueOf).collect(Collectors.toList());
        String idStr = StrUtil.join(",",ids);   // 拼成 "5,1" 形式：给下方 ORDER BY FIELD 用
        //3.根据用户id查询用户
        //SELECT *from tb_user where id IN(5,1) ORDER BY FIELD(id,5,1)
        // [保序关键笔] WHERE id IN 打乱顺序，ORDER BY FIELD(id,...) 按 ZSet 给出的顺序排回——
        // 榜单名次不能乱，这是 Redis 排序结果与 MySQL 回查的"接线"技巧
        List<UserDTO> userDTOS = userService.query()
                .in("id",ids).last("order by field(id,"+idStr+")").list()
                .stream()
                .map(user -> BeanUtil.copyProperties(user, UserDTO.class))   // 只回传脱敏三字段
                .collect(Collectors.toList());

        //4.返回
        return Result.ok(userDTOS);

    }

    // ───────────────────────── Feed 流（推模式） ─────────────────────────
    // 写扩散：发笔记时逐个粉丝投递 zadd；读扩散箱：时间戳游标 + 同分偏移滚动续读
    // 收件箱数据形态：feed:{粉丝id} = ZSet{member=笔记id, score=发布时间戳}
    @Override
    // saveBlog（发布笔记）：落库 + 推模式 Feed——把笔记 id 写进每个粉丝的收件箱
    // [推 vs 拉] 推模式写扩散但读零聚合；本项目粉丝量级小，推模式是正确选择
    public Result saveBlog(Blog blog) {
        // 获取登录用户
        UserDTO user = UserHolder.getUser();
        // 作者归属来自 ThreadLocal 而非请求参数：前端传什么都信不过，防冒名发帖
        blog.setUserId(user.getId());
        // 保存探店博文
        boolean isSuccess = save(blog);   // 先落库：笔记 id（AUTO 自增）生成后才能推送
        if(!isSuccess){   // 落库失败：没有 id 可推，直接失败返回
           return Result.fail("新增笔记失败");   // 失败要显式暴露：静默成功会让前端误以为发布完成
        }
        //查询笔记作者的所有粉丝 select* from tb_follow where follow_user_id=?
        // [推模式] 收件人 = 关注了作者的人（follow_user_id=作者id 的所有行）
        List<Follow> follows = followService.query().eq("follow_user_id", user.getId()).list();
        //推送笔记id给所有粉丝
        for (Follow follow : follows) {
            //获取粉丝id
            Long userId = follow.getUserId();
            //推送
            // 每个粉丝一个收件箱 key=feed:{粉丝id}：zadd(笔记id, 发布时间戳)——
            // 粉丝刷"关注页"时读自己的收件箱即可，无需聚合查询（写扩散换读性能）
            String key=FEED_KEY+userId;
            stringRedisTemplate.opsForZSet().add(key,blog.getId().toString(),System.currentTimeMillis());   // zadd 逐个投递：粉丝数大时此处是写放大点（推模式的代价）
        }
        // 返回id
        // 回传笔记 id：前端据此跳转详情页
        return Result.ok(blog.getId());
    }

    @Override
    // quertBlogOfFollow（Feed 滚动分页，接口名 quert 为历史拼写）：游标式读收件箱
    // [为什么不用页码分页] 收件箱持续插入，页码分页会重复/漏读；时间戳游标才能精确续读
    public Result quertBlogOfFollow(Long max, Integer offset) {
        //1.获取当前用户
        Long userId = UserHolder.getUser().getId();
        //2.查询收件箱  zrevrangebyscore key  min max limit offset count
        // [游标语义] max=上次请求返回的 minTime（从它往下找），offset=与 max 同分的再跳过几条；
        // 每页固定 2 条（教学演示值，生产可调大）
        String key=FEED_KEY+userId;   // 我的收件箱：关注页数据的唯一来源
        Set<ZSetOperations.TypedTuple<String>> typedTuples = stringRedisTemplate.opsForZSet()
                .reverseRangeByScoreWithScores(key, 0, max, offset, 2);   // ZREVRANGEBYSCORE：score 从 max 往下取 2 条，跳过 offset 条
        if(typedTuples==null||typedTuples.isEmpty()){   // 收件箱无数据或游标已走完
            // 收件箱读空：没有更多动态了
            return Result.ok();
        }
        //3.解析数据：blogId,minTime时间戳),offset
        // 从带分数的结果里同时提取笔记 id 和新的游标（minTime + offset）
        List<Long> ids=new ArrayList<>(typedTuples.size());
        long minTime=0;   // 本页最小时间戳：下一次请求的 max 游标
        int os=1;         // 与 minTime 同分的条数偏移：下一次请求的 offset 游标
        // 遍历本页所有条目（已按 score 降序）：边取 id 边更新游标
        for (ZSetOperations.TypedTuple<String> typedTuple : typedTuples) {
            //3.1.获取id
            ids.add(Long.valueOf( typedTuple.getValue()));   // member 即笔记 id（存时转过字符串）
            //3.2.获取分数（时间戳）
            long time=typedTuple.getScore().longValue();
            if(time==minTime){   // 与当前游标同分：并列条目，offset 累加
                // 与当前最小时间戳同分：并列，偏移量 +1——同分条目下次要跳过这么多
                os++;   // 偏移 +1：同一毫秒内发布的笔记，下次一起跳过
            }else {   // 更小的分数：游标基准推进到它
                // 更小的时间戳出现：刷新游标基准，偏移量重置为 1
                minTime = time;   // 新游标基准：下次从这往下取
                os = 1;   // 偏移重置：新基准第一条不跳
            }

        }
        //4.根据id查询blog
        // 同点赞榜的保序套路：IN 回查 + ORDER BY FIELD 按 Redis 给出的顺序还原
        String idStr = StrUtil.join(",", ids);
        List<Blog> blogs = query()
                .in("id", ids).last("order by field(id," + idStr + ")").list();   // ORDER BY FIELD：时间序（新→旧）不被 MySQL 打乱

        // 本页逐条补齐展示信息：作者昵称/头像 + 当前用户点赞状态
        for (Blog blog : blogs) {   // 逐条补充展示信息：作者 + 点赞状态
           //4.1.查询blog有关的用户
            // 逐条补作者信息：本页只有 2 条，单条查询可接受（热榜批量版是 N+1 优化示范）
            queryBlogUser(blog);
            //4.2查询blog是否点赞
            isBlogLiked(blog);
        }
        //5.封装并返回
        // 三件套一起回：数据 + 两个游标——前端下次原样带回，实现无缝滚动
        ScrollResult scrollResult = new ScrollResult();
        scrollResult.setList(blogs);   // 本页笔记列表
        scrollResult.setOffset(os);    // 新 offset 游标：同分并列数
        scrollResult.setMinTime(minTime);   // 新 max 游标：本页最小时间戳
        return Result.ok(scrollResult);   // 数据+双游标一起走：前端下次请求原样带回 max/offset

    }

    @Override
    // queryBlogById（笔记详情）：查单条 + 补作者 + 标点赞状态
    public Result  queryBlogById(Long id) {
        //1.查询blog
        Blog blog = getById(id);   // 主键直查：最快路径
        //2.查询blog关联的对象
        if(blog==null){   // 查无此笔记：分享链接失效/已删除
            // 笔记不存在：直接失败返回
            return Result.fail("博客不存在");
        }
        // 单条场景用单条版作者填充：一次 getById 足够，无需批量
        queryBlogUser(blog);
        //3.查询blog是否点赞
        isBlogLiked(blog);
        return Result.ok(blog);   // 完整笔记：正文+作者+点赞状态，详情页一次拿齐
    }

    // ───────────────────────── 私有辅助方法 ─────────────────────────
    // isBlogLiked：任何出口返回笔记前都要调的"状态标记器"
    // queryBlogUser / batchQueryBlogUser：作者信息填充的单条版与批量版（N+1 对照组）
    // isBlogLiked（点赞状态标记）：给 blog.isLike 回填 true/false，前端据此渲染红心
    // [谁在调用] 热榜/详情/Feed 三处都调：任何返回笔记给前端的出口都要标状态
    private void isBlogLiked(Blog blog) {
        //1.获取当前用户
        UserDTO user = UserHolder.getUser();
        if(user==null){   // 游客：不查 Redis，isLike 不回填
            //用户未登录，无需查询是否点赞
            // 游客视角：isLike 保持 null（JSON 序列化时 non_null 配置会把它剔除）
            return;
        }
        Long userId = user.getId();

        //2.判断当前用户有没有点赞
        // 与 updateLike 同一个 key：点赞时写进去的成员在这里查出来
        String key=BLOG_LIKED_KEY+blog.getId();
        Double score = stringRedisTemplate.opsForZSet().score(key, userId.toString());   // ZSCORE 查状态：与点赞操作读写同一个 ZSet
        blog.setIsLike(score!=null);   // 有 score = 点过：回填布尔标记
    }

    // queryBlogUser（作者信息填充·单条版）：把作者昵称/头像挂到 blog 上（数据库无此两列，纯展示字段）
    // [与批量版分工] 单条详情/小列表用它；分页大列表用批量版防 N+1
    private void queryBlogUser(Blog blog) {
        Long userId = blog.getUserId();   // 笔记上只存了作者 id：昵称头像要反查用户表
        User user = userService.getById(userId);   // 单条查库：调用量小的时候简单直接
        if (user != null) {   // 作者可能已注销：判空防御
            blog.setName(user.getNickName());   // @TableField(exist=false) 字段：只存在于响应 JSON
            blog.setIcon(user.getIcon());   // 头像同理：展示层字段，不落 tb_blog 表
        }
    }

    /**
     * 批量填充博文作者信息，减少 N+1 查询。
     */
    // batchQueryBlogUser（作者信息填充·批量版）：一页 N 条笔记只发 1 次用户查询
    // [N+1 是什么] 循环里每条各发一次 getById——10 条笔记 11 次 SQL；
    // 批量版收敛为 1 次 IN 查询 + 内存 Map 分发
    private void batchQueryBlogUser(List<Blog> blogs) {
        // 提取全部作者 id：去重（同一作者多条笔记只查一次）、滤空
        List<Long> userIds = blogs.stream()
                .map(Blog::getUserId)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.toList());
        if (userIds.isEmpty()) {   // 全页无作者可查：直接返回
            // 全页无作者可查：直接返回
            return;
        }
        // 一次 IN 查询 + 转 Map：后续按 id O(1) 命中——这就是 N+1 的标准解法
        Map<Long, User> userMap = userService.listByIds(userIds).stream()
                .collect(Collectors.toMap(User::getId, u -> u, (a, b) -> a));   // toMap 冲突合并取前者：防御重复 id
        for (Blog blog : blogs) {
            User user = userMap.get(blog.getUserId());   // Map 命中：不再发 SQL
            if (user != null) {   // 作者已注销的笔记跳过回填
                blog.setName(user.getNickName());   // 回填展示字段：与单条版行为一致
                blog.setIcon(user.getIcon());   // 头像同理：内存回填，零额外查询
            }
        }
    }

}

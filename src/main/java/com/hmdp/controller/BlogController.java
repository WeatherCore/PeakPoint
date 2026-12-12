package com.hmdp.controller;


// ═══════════════════════════════════════════════════════════════════
// BlogController（探店笔记接口层）—— 笔记 CRUD + 点赞 + Feed 流的端点集合。
// 端点一览：
//   POST /blog               发布笔记（需登录）
//   PUT  /blog/like/{id}     点赞/取消点赞（需登录）
//   GET  /blog/of/me         我的笔记分页（需登录）
//   GET  /blog/hot           热门笔记分页（白名单：游客可看热榜）
//   GET  /blog/{id}          笔记详情（需登录：详情页要标记"我是否点过赞"）
//   GET  /blog/likes/{id}    点赞榜 Top5（需登录）
//   GET  /blog/of/user       某用户的笔记分页（需登录）
//   GET  /blog/of/follow     关注页 Feed 滚动分页（需登录）
// 业务实现在 BlogServiceImpl；本类有两个端点直接用 MP 查询做简单分页。
// ═══════════════════════════════════════════════════════════════════
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.Blog;
import com.hmdp.entity.User;
import com.hmdp.service.IBlogService;
import com.hmdp.service.IUserService;
import com.hmdp.utils.SystemConstants;
import com.hmdp.utils.UserHolder;
import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;
import java.util.List;


@RestController
@RequestMapping("/blog")   // 类级前缀：/blog
public class BlogController {

    @Resource
    private IBlogService blogService;   // 笔记服务：发布/点赞/Feed 的实现者
    @Resource
    private IUserService userService;   // 用户服务：注入但本类未直接使用（历史残留）

    // ───────────────────────── 写路径（发笔记/点赞） ─────────────────────────

    // saveBlog（发布笔记）：@RequestBody 接收 JSON 笔记体——作者 id 由 Service 从 ThreadLocal 填（不信前端）
    // [入参边界] 前端只传 title/images/content/shopId：userId/liked 等字段服务端权威填充
    @PostMapping
    public Result saveBlog(@RequestBody Blog blog) {
       return blogService.saveBlog(blog);   // 转发：落库+推 Feed 在 Service
    }

    // likeBlog（点赞切换）：PUT 语义（幂等切换）——已赞则取消，未赞则点赞
    @PutMapping("/like/{id}")
    public Result likeBlog(@PathVariable("id") Long id) {
        // 修改点赞数量
        return blogService.updateLike(id);   // 转发：状态判断+双写在 Service
    }

    // queryMyBlog（我的笔记）：从 ThreadLocal 拿当前用户 → 按作者分页——只查自己写的
    @GetMapping("/of/me")
    public Result queryMyBlog(@RequestParam(value = "current", defaultValue = "1") Integer current) {
        // 获取登录用户
        UserDTO user = UserHolder.getUser();   // "我"来自会话而非参数：防越权查他人
        // 根据用户查询
        // MP 条件构造器直查：简单分页不走 Service（无复杂业务）
        Page<Blog> page = blogService.query()
                .eq("user_id", user.getId()).page(new Page<>(current, SystemConstants.MAX_PAGE_SIZE));
        // 获取当前页数据
        List<Blog> records = page.getRecords();
        return Result.ok(records);   // [注意] 未补作者信息：本人笔记页前端已知"我"，无需回填
    }

    // ───────────────────────── 读路径（热榜/详情/榜单/Feed） ─────────────────────────
    // hot 白名单游客可看；详情/榜单/Feed 需要登录态（要标记"我"的点赞状态）
    // [两个直查端点] queryMyBlog / queryBlogByUserId 是纯 MP 分页：业务太薄不值得下沉 Service
    /**
     * 分页查询
     * @param current
     * @return
     */
    // queryHotBlog（热榜）：白名单端点——游客也能刷首页热榜
    @GetMapping("/hot")
    public Result queryHotBlog(@RequestParam(value = "current", defaultValue = "1") Integer current) {
       return blogService.queryHotBlog(current);   // 转发：liked 排序+批量补作者+点赞标记在 Service
    }

    /**
     * 根据id查询
     * @param id
     * @return
     */
    // queryById（笔记详情）：详情页要显示"我是否点过赞"，所以需要登录态（不在白名单）
    @GetMapping("/{id}")
    public Result queryById(@PathVariable("id") Long id){
        return blogService.queryBlogById(id);   // 转发：查笔记+补作者+标点赞状态在 Service
    }

    // queryBlogLikes（点赞榜）：笔记详情页点赞人列表（最早点的前 5 人）
    @GetMapping("/likes/{id}")
    public Result queryBlogLikes(@PathVariable("id") Long id){
        return blogService.queryBlogLikes(id);   // 转发：ZSet 区间取值+保序回查在 Service
    }

    // queryBlogByUserId（某用户的笔记）：逛到别人主页时拉他的笔记列表——参数 currrent 是历史拼写
    @GetMapping("/of/user")
    public Result queryBlogByUserId(
            @RequestParam(value = "current",defaultValue = "1") Integer currrent,
            @RequestParam("id") Long id){
        //根据用户查询
        // 与 queryMyBlog 同款 MP 直查，只是作者 id 来自参数而非会话
        Page<Blog> page = blogService.query()
                .eq("user_id", id).page(new Page<>(currrent, SystemConstants.MAX_PAGE_SIZE));

        //获取当前页数据
        List<Blog> records = page.getRecords();
        return Result.ok(records);   // [注意] 未补作者信息：主页场景前端已知博主信息
    }
    // queryBlogOfFollow（关注页 Feed）：滚动分页端点——lastId/offset 两个游标参数由前端逐页回传
    @GetMapping("/of/follow")
    public Result queryBlogOfFollow(
            @RequestParam("lastId") Long max,
            @RequestParam(value = "offset",defaultValue = "0") Integer offset){
        return blogService.quertBlogOfFollow(max,offset);   // 转发：游标解析+收件箱读+保序回查在 Service

    }
}

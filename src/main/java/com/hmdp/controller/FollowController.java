package com.hmdp.controller;


// ═══════════════════════════════════════════════════════════════════
// FollowController（关注接口层）—— 关注关系三端点，全部需要登录。
//   PUT  /follow/{id}/{isFollow}   关注/取关（PUT 幂等语义）
//   GET  /follow/or/not/{id}       是否已关注（按钮状态）
//   GET  /follow/common/{id}       共同关注（Set 交集）
// 业务实现在 FollowServiceImpl（DB+Set 双写）。
// ═══════════════════════════════════════════════════════════════════
import com.hmdp.dto.Result;
import com.hmdp.service.IFollowService;
import org.springframework.web.bind.annotation.*;

import javax.annotation.Resource;

@RestController
@RequestMapping("/follow")   // 类级前缀：/follow
public class FollowController {
    @Resource
    private IFollowService followService;   // 关注服务：双写与交集的实现者
    /**
     * 关注，取关
     * @param followUserId
     * @param isFollow
     * @return
     */
    // follow（关注/取关）：两个路径参数——目标用户 id + 动作布尔值；PUT 语义保证幂等切换
    @PutMapping("/{id}/{isFollow}")
    public Result follow(@PathVariable("id") Long followUserId,@PathVariable("isFollow") Boolean isFollow){
        return followService.follow(followUserId,isFollow);   // 转发：DB+Set 双写在 Service
    }

    /**
     * 判断是否关注
     * @param followUserId
     * @return
     */
    // follow 重载（是否已关注）：URL 里 or/not 表达语义——返回 true/false 供前端渲染按钮
    @GetMapping("/or/not/{id}")
    public Result follow(@PathVariable("id") Long followUserId){
        return followService.isFollow(followUserId);   // 转发：count 查询在 Service
    }

    /**
     * 共同关注
     * @param id
     * @return
     */
    // followCommons（共同关注）：参数 id 是"对方"用户 id——SINTER 交集在 Service
    @GetMapping("/common/{id}")
    public Result followCommons(@PathVariable Long id){
        return followService.followCommons(id);   // 转发：Set 交集+用户回查在 Service
    }
}

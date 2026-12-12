package com.hmdp.service.impl;
// ═══════════════════════════════════════════════════════════════════
// FollowServiceImpl（关注服务）—— 社交关系的"双写"落地处：
//   MySQL tb_follow 表存持久真相（关注/取关/是否已关注都查它）；
//   Redis Set（follows:{userId}）存关注列表索引——唯一用途是 O(1) 求共同关注
//   交集（SINTER）。双写顺序铁律：先库后缓存，库失败不动缓存。
// 配套阅读：service/impl/BlogServiceImpl#saveBlog（推 Feed 时查粉丝走的是 DB 表）。
// ═══════════════════════════════════════════════════════════════════
import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.Follow;
import com.hmdp.entity.User;
import com.hmdp.mapper.FollowMapper;
import com.hmdp.service.IFollowService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.service.IUserService;
import com.hmdp.utils.RedisConstants;
import com.hmdp.utils.UserHolder;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;


@Service
public class FollowServiceImpl extends ServiceImpl<FollowMapper, Follow> implements IFollowService {

    // ───────────────────────── 依赖注入区 ─────────────────────────
    @Resource
    private StringRedisTemplate stringRedisTemplate;   // Redis 客户端：关注列表 Set 的增删与交集运算

    @Resource
    private IUserService userService;   // 用户服务：共同关注结果回查用户信息

    // [类级分工] 本类 DB 操作走 ServiceImpl 自带方法；Redis 只碰 Set 一种结构——
    // 关注列表 Set 的生命周期完全由本类的双写逻辑维护，没有 TTL 也没有预热

    // ───────────────────────── 关注/取关（DB+Set 双写） ─────────────────────────
    // 写路径：先库后缓存；读路径：isFollow 查 DB，共同关注走 Set 交集

    @Override
    // follow（关注/取关）：DB 与 Redis Set 双写——DB 是持久真相，Set 是"求共同关注"的加速索引
    // [为什么双写] 判断是否关注只需查 DB；但共同关注要"我的关注列表 ∩ 对方的关注列表"，
    // 这个集合运算交给 Redis Set 的 SINTER 一次完成，避免 DB 写复杂联表
    // [取关对称性] 关注写两处、取关删两处——任何一侧漏删都会造成索引与库不一致
    public Result follow(Long followUserId, Boolean isFollow) {
        //获取登录用户
        Long userId = UserHolder.getUser().getId();
        // 我自己的关注列表 key：follows:{我的id}，member=被我关注的人
        // [key 设计] 按"关注者"维度建 Set：求共同关注时两个 Set 天然对齐
        String key = RedisConstants.FOLLOW_KEY + userId;
        //1.判断关注还是取关
        if(isFollow) {   // true = 关注：写关系 + 进 Set
            //2.关注
            Follow follow = new Follow();   // 组装关系行：两个字段定位唯一关系
            follow.setFollowUserId(followUserId);   // 被关注的人
            follow.setUserId(userId);               // 关注的发起人=我
            boolean isSuccess = save(follow);   // 关系先落库：持久层是权威记录
            if(isSuccess){   // 库成功才写缓存：保证 Set 是库的忠实索引
                //把关注用户的id，放入redis的set集合 sadd userId followUserId
                // [双写顺序] 库成功才写 Set：Set 只是索引，挂了可以重建；反过来则会出现"索引有、库没有"的幽灵关注
                stringRedisTemplate.opsForSet().add(key,followUserId.toString());   // SADD：Set 成员=被我关注的人 id
            }
        }else {   // false = 取关：删关系 + 出 Set
            //3.取关
            // 按两个 id 精确删除关系行
            boolean isSuccess = remove(new QueryWrapper<Follow>()
                    .eq("user_id", userId)
                    .eq("follow_user_id", followUserId));
            // 移除
            if(isSuccess){   // 确实删掉了才动缓存：没删掉（本来就没关注）不产生缓存副作用
                // 对称操作：Set 里同步移除，交集结果随之更新
                stringRedisTemplate.opsForSet().remove(key,followUserId.toString());   // SREM：移出关注列表
            }
        }
        // [双写完整性检查] 两个分支的四步操作：save+SADD / remove+SREM——
        // 面试可讲：若要严格一致，可改为"先操作 DB，事务提交后异步补偿写 Redis"
        return Result.ok();   // 重复关注/重复取关都收敛到同一终态（幂等）
    }

    @Override
    // isFollow（是否已关注）：查关系表计数——前端据此渲染"关注/已关注"按钮
    // [为什么不走 Redis] 单点查询 DB 毫秒级且绝对准确；Set 只为集合运算而生，单查不走它
    // [SQL 形态] SELECT COUNT(*) FROM tb_follow WHERE user_id=? AND follow_user_id=?
    // [性能注] 查询走 (user_id, follow_user_id) 索引——tb_follow 表唯一需要的索引就这一个
    public Result isFollow(Long followUserId) {
        Long userId = UserHolder.getUser().getId();
        //1.查询是否关注select* from tb_follow where user_id=？ and follow_id=?
        // count 查询：命中即 >0 = 已关注（没用 Redis Set 判断：单点查询 DB 毫秒级，不值得绕）
        Integer count = query().eq("user_id", userId).eq("follow_user_id", followUserId).count();
            return Result.ok(count>0);   // count>0 = 关注关系存在 = 已关注

    }

    // ───────────────────────── 共同关注（SINTER 交集） ─────────────────────────
    // 前提：双方关注时 Set 都已同步写入；输入：对方用户 id；输出：共同关注用户列表
    @Override
    // followCommons（共同关注）：我关注的 Set 与对方关注的 Set 求交集——Redis 一次算完，不用写联表 SQL
    // [DB 版对照] MySQL 要写 SELECT user_id FROM tb_follow WHERE user_id IN (我,对方)
    // GROUP BY user_id HAVING COUNT(DISTINCT follow_user_id)=2——Set 一行 SINTER 搞定
    // [复杂度对照] SINTER O(N)（N=较小集合大小）内存计算 vs DB 联表磁盘扫描+临时表
    public Result followCommons(Long id) {
        //获取当前用户
        Long userId = UserHolder.getUser().getId();
        String key = RedisConstants.FOLLOW_KEY + userId;
        //求交集
        // 对方的关注列表 key：follows:{对方id}——SINTER 一次返回两人都关注的人
        // [前提] 双方关注时都同步写入了 Set（见 follow 方法的双写），交集才准确
        String key2 = RedisConstants.FOLLOW_KEY + id;
        Set<String> intersect = stringRedisTemplate.opsForSet().intersect(key, key2);   // SINTER：两人关注列表的交集即"共同关注"
        if(intersect==null||intersect.isEmpty()){   // 无交集：双方互不关注同一人
            // 无共同关注：返回空列表
            return Result.ok(Collections.emptyList());
        }
        //解析出id
        // member 是字符串形式的目标用户 id：转回 Long
        // [Set 无序提示] SINTER 结果无序——共同关注列表不保证任何排序，前端按需处理
        List<Long> ids = intersect.stream().map(Long::valueOf).collect(Collectors.toList());

        //查询用户
        // 一次 IN 查询拿齐共同关注的人：转脱敏 DTO 回传
        // [脱敏红线] 只回 id/昵称/头像：共同关注列表不给手机号等敏感字段
        List<UserDTO> userDTOS = userService
                .listByIds(ids).stream()
                .map(user -> BeanUtil.copyProperties(user, UserDTO.class))   // 脱敏：只回 id/昵称/头像
                .collect(Collectors.toList());

        return Result.ok(userDTOS);   // 共同关注用户列表：前端渲染"你们共同关注了 X"

    }
}

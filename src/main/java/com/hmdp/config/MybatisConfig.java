package com.hmdp.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// ═══════════════════════════════════════════════════════════════════
// MybatisConfig（MyBatis-Plus 配置）—— 注册分页插件。
// 没有 PaginationInnerInterceptor 时，Page 查询不发 LIMIT、count 也不执行，
// 会把整表拉回内存"伪分页"；注册后 MyBatis-Plus 的 page() 才是真·物理分页。
// [本类只有这一个 Bean] 项目对 MP 的全部定制就这一处——其余 CRUD 能力
// 全部来自 BaseMapper/IService 的开箱即用，这也是 MP 的设计哲学。
// ═══════════════════════════════════════════════════════════════════
@Configuration
public class MybatisConfig {

    // mybatisPlusInterceptor（MP 插件链）：MyBatis-Plus 的一切内部插件都挂在它上面
    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {

        // 插件总装容器：MybatisPlusInterceptor
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();   
        // 挂载分页内部插件：它会在 SQL 执行前改写语句——拼接 LIMIT offset,size 并补发 count 查询
        interceptor.addInnerInterceptor(new PaginationInnerInterceptor(DbType.MYSQL));
        
        // 注册成 Bean交给容器：MP 自动装配发现它后激活整个插件链
        return interceptor;   
    }
}

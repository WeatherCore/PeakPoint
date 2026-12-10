package com.hmdp.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hmdp.entity.Voucher;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface VoucherMapper extends BaseMapper<Voucher> {

    // queryVoucherOfShop（店铺券列表）：唯一手写 SQL 方法——实现见 resources/mapper/VoucherMapper.xml
    // [为什么手写] 需要两张表 LEFT JOIN（券表+秒杀表带库存）：BaseMapper 单表 CRUD 覆盖不了
    // [@Param] 把 shopId 命名传给 XML 的 #{shopId} 占位符
    List<Voucher> queryVoucherOfShop(@Param("shopId") Long shopId);
}

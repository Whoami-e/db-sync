package com.example.sync.mapper;

import java.time.LocalDate;
import java.util.List;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import com.example.sync.model.Order;

/**
 * 源端固定 SQL：按业务日期 order_date = 目标日期，主键 order_id 游标翻页。
 * 只有一个日期参数，不需要时间区间。
 */
public interface OrderSourceMapper {

    @Select({
            "<script>",
            "<![CDATA[",
            "SELECT order_id, order_no, amount, order_date",
            "  FROM public.orders",
            " WHERE order_date = #{targetDate}",
            "]]>",
            "<if test='cursorId != null'>",
            "<![CDATA[   AND order_id > #{cursorId} ]]>",
            "</if>",
            "<![CDATA[ ORDER BY order_id LIMIT #{limit} ]]>",
            "</script>"
    })
    List<Order> page(@Param("targetDate") LocalDate targetDate,
                     @Param("cursorId") String cursorId,
                     @Param("limit") int limit);
}

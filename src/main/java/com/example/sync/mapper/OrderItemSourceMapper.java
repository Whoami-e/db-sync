package com.example.sync.mapper;

import java.time.LocalDate;
import java.util.List;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import com.example.sync.model.OrderItem;

/**
 * 子表固定 SQL：明细表没有日期列，用 EXISTS 取"父单属于目标日期"的明细。
 * 依赖直接由 SQL 表达，不需要把父单主键搬到内存。
 */
public interface OrderItemSourceMapper {

    @Select({
            "<script>",
            "<![CDATA[",
            "SELECT i.item_id, i.order_id, i.sku, i.qty, i.price",
            "  FROM public.order_item i",
            " WHERE EXISTS (",
            "        SELECT 1 FROM public.orders o",
            "         WHERE o.order_id = i.order_id",
            "           AND o.order_date = #{targetDate})",
            "]]>",
            "<if test='cursorId != null'>",
            "<![CDATA[   AND i.item_id > #{cursorId} ]]>",
            "</if>",
            "<![CDATA[ ORDER BY i.item_id LIMIT #{limit} ]]>",
            "</script>"
    })
    List<OrderItem> page(@Param("targetDate") LocalDate targetDate,
                         @Param("cursorId") String cursorId,
                         @Param("limit") int limit);
}

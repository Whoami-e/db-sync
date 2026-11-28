package com.example.sync.mapper;

import java.time.LocalDate;
import java.util.List;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import com.example.sync.model.Order;

/**
 * 源端（Oracle）固定 SQL：按业务日期取数 + 主键游标翻页。
 *
 * <p>Oracle 没有 {@code LIMIT}：
 * <ul>
 *   <li>12c 及以上：{@code FETCH FIRST n ROWS ONLY}（支持绑定参数）；</li>
 *   <li>11g：需要 {@code SELECT * FROM (...) WHERE ROWNUM <= n} 包一层。</li>
 * </ul>
 * 这里用 12c 的写法；如果是 11g，换成注释里的 11g 版本即可。
 */
public interface OracleOrderSourceMapper {

    // 11g 版本（供参考）：
    // SELECT * FROM (
    //   SELECT order_id, order_no, amount, order_date FROM ORD_SRC.ORDERS
    //    WHERE order_date = #{targetDate}
    //      AND order_id > #{cursorId}
    //    ORDER BY order_id
    // ) WHERE ROWNUM <= #{limit}

    @Select({
            "<script>",
            "SELECT order_id, order_no, amount, order_date",
            "  FROM ORD_SRC.ORDERS",
            " WHERE order_date = #{targetDate}",
            "<if test='cursorId != null'>",
            "<![CDATA[   AND order_id > #{cursorId} ]]>",
            "</if>",
            "<![CDATA[ ORDER BY order_id FETCH FIRST #{limit} ROWS ONLY ]]>",
            "</script>"
    })
    List<Order> page(@Param("targetDate") LocalDate targetDate,
                     @Param("cursorId") String cursorId,
                     @Param("limit") int limit);
}

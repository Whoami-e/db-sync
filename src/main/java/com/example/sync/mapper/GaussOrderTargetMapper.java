package com.example.sync.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import com.example.sync.model.Order;

/**
 * 目标端（高斯/PG 系）的"无 MERGE"写法：先 UPDATE，不存在再 INSERT。
 *
 * <p>为什么不用 {@code MERGE INTO}：高斯（openGauss/PG 兼容模式）不一定支持；
 * 这个写法是标准 SQL，任何 PG 系都能跑，且在 BATCH 执行器下同样只产生两次语句。
 *
 * <p>如果目标库支持 {@code INSERT ... ON CONFLICT}（PG 9.5+ / 部分高斯版本），
 * 可以换成单条语句，性能更好：
 * <pre>
 * INSERT INTO public.orders (order_id, order_no, amount, order_date)
 * VALUES (#{r.orderId}, #{r.orderNo}, #{r.amount}, #{r.orderDate})
 * ON CONFLICT (order_id) DO UPDATE SET
 *     order_no = EXCLUDED.order_no,
 *     amount = EXCLUDED.amount,
 *     order_date = EXCLUDED.order_date
 * </pre>
 *
 * <p>注意两点：
 * <ul>
 *   <li>BATCH 执行器下 {@code updateOne} 的返回值不可靠（MyBatis 返回固定哨兵值），
 *       所以不能"更新返回 0 才插入"，必须两条语句都发；</li>
 *   <li>调用时<b>按语句分组</b>（先全部 update，再全部 insert），不要逐行交替，
 *       否则 BATCH 会退化成每行一个 batch。</li>
 * </ul>
 */
public interface GaussOrderTargetMapper {

    /** 已存在则更新；不存在时影响 0 行，不报错 */
    @Update({
            "UPDATE public.orders",
            "   SET order_no = #{r.orderNo}, amount = #{r.amount}, order_date = #{r.orderDate}",
            " WHERE order_id = #{r.orderId}"
    })
    int updateOne(@Param("r") Order row);

    /** 不存在才插入；已存在时影响 0 行 */
    @Update({
            "INSERT INTO public.orders (order_id, order_no, amount, order_date)",
            "SELECT CAST(#{r.orderId} AS VARCHAR(40)),",
            "       CAST(#{r.orderNo} AS VARCHAR(64)),",
            "       CAST(#{r.amount} AS NUMERIC(10,2)),",
            "       CAST(#{r.orderDate} AS DATE)",
            " WHERE NOT EXISTS (",
            "       SELECT 1 FROM public.orders",
            "        WHERE order_id = CAST(#{r.orderId} AS VARCHAR(40))",
            " )"
    })
    int insertIfAbsent(@Param("r") Order row);
}

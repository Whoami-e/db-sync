package com.example.sync.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import com.example.sync.model.Order;

/**
 * 目标端：单行 MERGE，配合 BATCH 执行器攒批提交。
 * 不要写成一条 SQL 里 UNION ALL 多行——执行计划会随行数膨胀，反而更慢。
 * CAST(#{...} AS 类型) 是为了兼容 H2 的 Oracle 模式，真实 Oracle 同样合法。
 */
public interface OrderTargetMapper {

    @Update({
            "MERGE INTO ORDER_SYNC.ORDERS t USING (SELECT",
            "  CAST(#{r.orderId} AS VARCHAR2(40)) AS ORDER_ID,",
            "  CAST(#{r.orderNo} AS VARCHAR2(64)) AS ORDER_NO,",
            "  CAST(#{r.amount} AS NUMBER(10,2)) AS AMOUNT,",
            "  CAST(#{r.orderDate} AS DATE) AS ORDER_DATE",
            "  FROM DUAL) s ON (t.ORDER_ID = s.ORDER_ID)",
            "WHEN MATCHED THEN UPDATE SET",
            "  t.ORDER_NO = s.ORDER_NO, t.AMOUNT = s.AMOUNT, t.ORDER_DATE = s.ORDER_DATE",
            "WHEN NOT MATCHED THEN INSERT (ORDER_ID, ORDER_NO, AMOUNT, ORDER_DATE)",
            "  VALUES (s.ORDER_ID, s.ORDER_NO, s.AMOUNT, s.ORDER_DATE)"
    })
    int mergeOne(@Param("r") Order row);
}

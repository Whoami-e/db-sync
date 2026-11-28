package com.example.sync.mapper;

import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import com.example.sync.model.OrderItem;

/** 子表：单行 MERGE，BATCH 攒批 */
public interface OrderItemTargetMapper {

    @Update({
            "MERGE INTO ORDER_SYNC.ORDER_ITEM t USING (SELECT",
            "  CAST(#{r.itemId} AS VARCHAR2(40)) AS ITEM_ID,",
            "  CAST(#{r.orderId} AS VARCHAR2(40)) AS ORDER_ID,",
            "  CAST(#{r.sku} AS VARCHAR2(64)) AS SKU,",
            "  CAST(#{r.qty} AS NUMBER(9)) AS QTY,",
            "  CAST(#{r.price} AS NUMBER(10,2)) AS PRICE",
            "  FROM DUAL) s ON (t.ITEM_ID = s.ITEM_ID)",
            "WHEN MATCHED THEN UPDATE SET",
            "  t.ORDER_ID = s.ORDER_ID, t.SKU = s.SKU, t.QTY = s.QTY, t.PRICE = s.PRICE",
            "WHEN NOT MATCHED THEN INSERT (ITEM_ID, ORDER_ID, SKU, QTY, PRICE)",
            "  VALUES (s.ITEM_ID, s.ORDER_ID, s.SKU, s.QTY, s.PRICE)"
    })
    int mergeOne(@Param("r") OrderItem row);
}

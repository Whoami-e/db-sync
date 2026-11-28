package com.example.sync.model;

import java.math.BigDecimal;

/** 订单明细行：没有日期列，取数条件由父单的业务日期决定（EXISTS） */
public class OrderItem {

    /** 主键：UUID 字符串 */
    private String itemId;
    /** 所属订单主键（UUID 字符串），用于 EXISTS 关联父单的业务日期 */
    private String orderId;
    /** 商品编码 */
    private String sku;
    /** 数量 */
    private Integer qty;
    /** 单价 */
    private BigDecimal price;

    public String getItemId() {
        return itemId;
    }

    public void setItemId(String itemId) {
        this.itemId = itemId;
    }

    public String getOrderId() {
        return orderId;
    }

    public void setOrderId(String orderId) {
        this.orderId = orderId;
    }

    public String getSku() {
        return sku;
    }

    public void setSku(String sku) {
        this.sku = sku;
    }

    public Integer getQty() {
        return qty;
    }

    public void setQty(Integer qty) {
        this.qty = qty;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public void setPrice(BigDecimal price) {
        this.price = price;
    }
}

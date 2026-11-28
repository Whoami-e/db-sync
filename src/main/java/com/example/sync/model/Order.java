package com.example.sync.model;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 订单行：按业务日期 orderDate 取数 */
public class Order {

    /** 主键：UUID 字符串（游标翻页与 MERGE 的匹配键） */
    private String orderId;
    /** 订单号 */
    private String orderNo;
    /** 金额，Oracle 侧建议 NUMBER(10,2) */
    private BigDecimal amount;
    /** 业务日期：取数条件就是它等于目标日期 */
    private LocalDate orderDate;

    public String getOrderId() {
        return orderId;
    }

    public void setOrderId(String orderId) {
        this.orderId = orderId;
    }

    public String getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(String orderNo) {
        this.orderNo = orderNo;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public void setAmount(BigDecimal amount) {
        this.amount = amount;
    }

    public LocalDate getOrderDate() {
        return orderDate;
    }

    public void setOrderDate(LocalDate orderDate) {
        this.orderDate = orderDate;
    }
}

package com.example.sync.job;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.example.sync.config.SqlTemplates;
import com.example.sync.config.SyncProperties;
import com.example.sync.core.Mybatis;
import com.example.sync.mapper.OrderSourceMapper;
import com.example.sync.mapper.OrderTargetMapper;
import com.example.sync.model.Order;

/**
 * 任务 order-migration 的第 1 环：public.orders -> ORDER_SYNC.ORDERS（父表，无依赖）
 */
@Component
public class OrdersSyncJob extends AbstractKeysetSyncJob<Order> {

    private static final String TASK = "order-migration";
    private static final String SOURCE = "gauss";
    private static final String TARGET = "oracle";

    private final SqlTemplates.Db source;
    private final SqlTemplates.Db target;

    public OrdersSyncJob(SqlTemplates templates, SyncProperties props) {
        super(props);
        this.source = templates.source(SOURCE);
        this.target = templates.target(TARGET);
    }

    @Override
    public String taskId() {
        return TASK;
    }

    @Override
    public String id() {
        return "orders";
    }

    @Override
    public String jobName() {
        return "public.orders -> ORDER_SYNC.ORDERS";
    }

    @Override
    public String sourceName() {
        return SOURCE;
    }

    @Override
    public String targetName() {
        return TARGET;
    }

    /** 取一页：order_date = 目标日期，主键 order_id 游标翻页（日期来自 params.targetDate） */
    @Override
    protected List<Order> fetchPage(Map<String, Object> params, Object[] cursor, int limit) {
        final java.time.LocalDate targetDate = requireTargetDate(params);
        final String cursorId = cursor == null ? null : (String) cursor[0];
        return Mybatis.read(source,
                session -> session.getMapper(OrderSourceMapper.class).page(targetDate, cursorId, limit));
    }

    /** 写一批：BATCH 会话内逐行 MERGE，结束时 flush + commit */
    @Override
    protected void writeBatch(List<Order> chunk) {
        Mybatis.write(target, session -> {
            OrderTargetMapper mapper = session.getMapper(OrderTargetMapper.class);
            for (Order row : chunk) {
                mapper.mergeOne(row);
            }
        });
    }

    /** 游标取主键，用于推进下一页 */
    @Override
    protected Object[] cursorOf(Order lastRow) {
        return new Object[] { lastRow.getOrderId() };
    }
}

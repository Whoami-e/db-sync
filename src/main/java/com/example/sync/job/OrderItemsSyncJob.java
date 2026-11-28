package com.example.sync.job;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.example.sync.config.SqlTemplates;
import com.example.sync.config.SyncProperties;
import com.example.sync.core.Mybatis;
import com.example.sync.mapper.OrderItemSourceMapper;
import com.example.sync.mapper.OrderItemTargetMapper;
import com.example.sync.model.OrderItem;

/**
 * 任务 order-migration 的第 2 环：public.order_item -> ORDER_SYNC.ORDER_ITEM（依赖 orders，父单业务日期决定取数）
 */
@Component
public class OrderItemsSyncJob extends AbstractKeysetSyncJob<OrderItem> {

    private static final String TASK = "order-migration";
    private static final String SOURCE = "gauss";
    private static final String TARGET = "oracle";

    private final SqlTemplates.Db source;
    private final SqlTemplates.Db target;

    public OrderItemsSyncJob(SqlTemplates templates, SyncProperties props) {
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
        return "orderItems";
    }

    @Override
    public String jobName() {
        return "public.order_item -> ORDER_SYNC.ORDER_ITEM";
    }

    @Override
    public String sourceName() {
        return SOURCE;
    }

    @Override
    public String targetName() {
        return TARGET;
    }

    @Override
    public java.util.List<String> dependsOn() {
        return java.util.Arrays.asList("orders");
    }

    /** 取一页：父单 order_date = 目标日期（EXISTS），主键 item_id 游标翻页（日期来自 params.targetDate） */
    @Override
    protected List<OrderItem> fetchPage(Map<String, Object> params, Object[] cursor, int limit) {
        final java.time.LocalDate targetDate = requireTargetDate(params);
        final String cursorId = cursor == null ? null : (String) cursor[0];
        return Mybatis.read(source,
                session -> session.getMapper(OrderItemSourceMapper.class).page(targetDate, cursorId, limit));
    }

    /** 写一批：BATCH 会话内逐行 MERGE，结束时 flush + commit */
    @Override
    protected void writeBatch(List<OrderItem> chunk) {
        Mybatis.write(target, session -> {
            OrderItemTargetMapper mapper = session.getMapper(OrderItemTargetMapper.class);
            for (OrderItem row : chunk) {
                mapper.mergeOne(row);
            }
        });
    }

    /** 游标取主键，用于推进下一页 */
    @Override
    protected Object[] cursorOf(OrderItem lastRow) {
        return new Object[] { lastRow.getItemId() };
    }
}

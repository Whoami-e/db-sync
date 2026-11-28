package com.example.sync.job;

import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.example.sync.config.SqlTemplates;
import com.example.sync.config.SyncProperties;
import com.example.sync.core.Mybatis;
import com.example.sync.mapper.GaussOrderTargetMapper;
import com.example.sync.mapper.OracleOrderSourceMapper;
import com.example.sync.model.Order;

/**
 * 演示任务 oracle-to-gauss：Oracle（ORD_SRC.ORDERS）→ 高斯（public.orders）。
 *
 * <p>和 order-migration 的区别只在两端 SQL：
 * <ul>
 *   <li>源端用 {@code FETCH FIRST n ROWS ONLY}（Oracle 没有 LIMIT）；</li>
 *   <li>目标端用 {@code UPDATE + INSERT ... NOT EXISTS}（高斯不一定支持 MERGE）。</li>
 * </ul>
 * 分页、攒批、事务、依赖、重试、执行记录全部复用现有框架。
 */
@Component
public class OracleToGaussOrdersJob extends AbstractKeysetSyncJob<Order> {

    private static final String TASK = "oracle-to-gauss";
    private static final String SOURCE = "oracle";
    private static final String TARGET = "gauss";

    private final SqlTemplates.Db source;
    private final SqlTemplates.Db target;

    public OracleToGaussOrdersJob(SqlTemplates templates, SyncProperties props) {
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
        return "ORD_SRC.ORDERS -> public.orders";
    }

    @Override
    public String sourceName() {
        return SOURCE;
    }

    @Override
    public String targetName() {
        return TARGET;
    }

    /** 取一页：Oracle 的 FETCH FIRST，日期来自 params.targetDate */
    @Override
    protected List<Order> fetchPage(Map<String, Object> params, Object[] cursor, int limit) {
        final java.time.LocalDate targetDate = requireTargetDate(params);
        final String cursorId = cursor == null ? null : (String) cursor[0];
        return Mybatis.read(source,
                session -> session.getMapper(OracleOrderSourceMapper.class).page(targetDate, cursorId, limit));
    }

    /**
     * 写一批：先全部 UPDATE，再全部 INSERT ... WHERE NOT EXISTS；整批一个事务。
     *
     * <p><b>不要写成逐行交替</b>（update、insert、update、insert…）。
     * MyBatis 的 BATCH 执行器在语句切换时会新开一个 batch，
     * 交替调用会让每行都变成"一个只有 1 行的 batch"，批处理完全失效，退化成逐行往返。
     * 按语句分组后，一批 N 行只需要 2 次网络往返。
     *
     * <p>顺序为什么不能反：先 UPDATE 不会产生新行，随后 INSERT 的 NOT EXISTS 仍能插进去；
     * 已存在的行被 UPDATE 后，INSERT 的 NOT EXISTS 会跳过。反过来先插后更，语义也一样，
     * 但先更新可以减少一次无谓的插入尝试。
     */
    @Override
    protected void writeBatch(List<Order> chunk) {
        Mybatis.write(target, session -> {
            GaussOrderTargetMapper mapper = session.getMapper(GaussOrderTargetMapper.class);
            // 第一遍：所有已存在的行就地更新（不存在的行影响 0 行）
            for (Order row : chunk) {
                mapper.updateOne(row);
            }
            // 第二遍：只补插不存在的行
            for (Order row : chunk) {
                mapper.insertIfAbsent(row);
            }
        });
    }

    @Override
    protected Object[] cursorOf(Order lastRow) {
        return new Object[] { lastRow.getOrderId() };
    }
}

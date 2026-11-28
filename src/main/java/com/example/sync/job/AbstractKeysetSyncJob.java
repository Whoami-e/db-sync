package com.example.sync.job;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.example.sync.config.SyncProperties;
import com.example.sync.core.TaskParams;
import com.example.sync.core.TaskTimeoutException;

/**
 * 单表同步的通用骨架：<b>主键游标分页 + 按行 MERGE + BATCH 攒批 + 每批一个事务</b>。
 *
 * <h3>为什么这样写</h3>
 * <ul>
 *   <li><b>游标而不是 offset</b>：{@code WHERE biz_date = ? AND id > ? ORDER BY id LIMIT ?}，
 *       深分页不会越来越慢；也不会因为源端插入新行而错位。</li>
 *   <li><b>按行 MERGE 而不是整页 UNION ALL</b>：每行一条单行 MERGE，交给 JDBC batch 攒批。
 *       整页 UNION ALL 会让执行计划随行数膨胀，实测慢 2.7~11 倍。</li>
 *   <li><b>读写批大小分开</b>：{@code readPageSize} 决定网络往返次数，
 *       {@code writeBatchSize} 决定事务大小，两者最优值不同。</li>
 *   <li><b>每页开始检查超时</b>：到点抛 {@link TaskTimeoutException}，
 *       由 {@code TaskRunner} 记 TIMEOUT 并停止后续表。</li>
 *   <li><b>周期性进度日志</b>：长任务在 INFO 级别下也能看到"已经迁移了多少行"，
 *       间隔由 {@code sync.progress-log-interval-seconds} 控制，0 表示关闭。
 *       日志只在每批写完后检查，不会额外开线程。</li>
 * </ul>
 *
 * <p>参数是自由 Map，本类只负责透传；业务含义（比如取哪天）由子类用
 * {@link #requireTargetDate(Map)} 或 {@link TaskParams} 自行解释。
 */
public abstract class AbstractKeysetSyncJob<ROW> implements TableSyncJob {

    protected static final Logger log = LoggerFactory.getLogger(AbstractKeysetSyncJob.class);

    protected final SyncProperties props;

    protected AbstractKeysetSyncJob(SyncProperties props) {
        this.props = props;
    }

    /**
     * 取一页数据。
     *
     * @param params 任务参数（原样传入，由子类解释）
     * @param cursor 上一页最后一行的游标；null 表示第一页
     * @param limit  本页最多取多少行（来自 read-page-size）
     */
    protected abstract List<ROW> fetchPage(Map<String, Object> params, Object[] cursor, int limit);

    /**
     * 把一批数据写入目标库。
     * <p>实现方需要：开 BATCH 会话 → 逐行 mergeOne → flushStatements → commit；
     * 异常时 rollback。可以复用 {@code Mybatis.write(...)}。
     */
    protected abstract void writeBatch(List<ROW> chunk);

    /** 取该行的游标值，用于推进下一页 */
    protected abstract Object[] cursorOf(ROW lastRow);

    /**
     * 从参数里取业务日期（约定键名 {@code targetDate}）。
     * 支持 2026-11-20 / T / T-1 / yesterday，见 {@link TaskParams#resolveDate}。
     *
     * @throws IllegalArgumentException 没有配置或写法不对
     */
    protected LocalDate requireTargetDate(Map<String, Object> params) {
        LocalDate date = TaskParams.date(params, TaskParams.TARGET_DATE);
        if (date == null) {
            throw new IllegalArgumentException(jobName() + " 缺少参数 params."
                    + TaskParams.TARGET_DATE + "（支持 2026-11-20 / T / T-1）");
        }
        return date;
    }

    @Override
    public long sync(Map<String, Object> params, long deadlineMillis) {
        final int readPage = Math.max(1, props.getReadPageSize());
        final int writeBatch = Math.max(1, props.getWriteBatchSize());
        final int progressSeconds = Math.max(0, props.getProgressLogIntervalSeconds());
        final long progressIntervalMs = progressSeconds * 1000L;
        final long begin = now();
        final String paramsDesc = TaskParams.describe(params);

        log.info("[{}] {} [{}] 开始同步：读页 {} 行，写批 {} 行{}，{}", taskId(), jobName(), paramsDesc,
                readPage, writeBatch, props.isDryRun() ? "（DRY-RUN，不写库）" : "",
                progressSeconds > 0 ? "每 " + progressSeconds + " 秒打印一次进度" : "进度日志已关闭");

        Object[] cursor = null;
        long total = 0;
        int pageNo = 0;
        long lastProgressAt = begin;

        while (true) {
            // 每页开始前检查一次截止时间：不能打断正在执行的 SQL，
            // 但能保证"卡住之后不会继续处理后面的页"
            if (now() > deadlineMillis) {
                throw new TaskTimeoutException(jobName() + " 已超过任务超时时间，处理到第 " + pageNo
                        + " 页、共 " + total + " 行");
            }

            List<ROW> page = fetchPage(params, cursor, readPage);
            if (page == null || page.isEmpty()) {
                break;
            }
            pageNo++;

            if (props.isDryRun()) {
                log.info("[DRY-RUN] {} [{}] 第 {} 页 {} 行，跳过写入", jobName(), paramsDesc, pageNo, page.size());
                total += page.size();
                cursor = cursorOf(page.get(page.size() - 1));
                long t = now();
                if (shouldLogProgress(lastProgressAt, t, progressIntervalMs)) {
                    logProgress(paramsDesc, total, pageNo, begin, t, cursor);
                    lastProgressAt = t;
                }
            } else {
                // 一页可能被切成多个事务；批越小，失败回滚的范围越小
                for (int start = 0; start < page.size(); start += writeBatch) {
                    List<ROW> chunk = page.subList(start, Math.min(page.size(), start + writeBatch));
                    writeBatch(chunk);
                    total += chunk.size();
                    // 每写完一批就推进游标，顺便作为进度日志里的"当前位置"
                    cursor = cursorOf(chunk.get(chunk.size() - 1));
                    long t = now();
                    if (shouldLogProgress(lastProgressAt, t, progressIntervalMs)) {
                        logProgress(paramsDesc, total, pageNo, begin, t, cursor);
                        lastProgressAt = t;
                    }
                }
            }

            // 不满一页说明已经到末尾，省掉一次空查询
            if (page.size() < readPage) {
                break;
            }
        }

        long ms = now() - begin;
        log.info("[{}] {} [{}] 完成：{} 行 / {} 页，耗时 {} ms{}", taskId(), jobName(), paramsDesc, total, pageNo, ms,
                ms > 0 ? "（约 " + (total * 1000L / ms) + " 行/秒）" : "");
        return total;
    }

    /**
     * 当前时间（epoch ms）。抽成方法是为了让测试能模拟"跑了很久"，
     * 真实运行就是系统时钟。
     */
    protected long now() {
        return System.currentTimeMillis();
    }

    /** 距上次进度日志是否已经超过间隔；间隔 <= 0 表示关闭 */
    private static boolean shouldLogProgress(long lastLogAt, long now, long intervalMs) {
        return intervalMs > 0 && now - lastLogAt >= intervalMs;
    }

    /** 一条 INFO 进度：已处理行数、页数、耗时、吞吐、当前游标 */
    private void logProgress(String paramsDesc, long total, int pageNo, long begin, long now, Object[] cursor) {
        long elapsed = now - begin;
        log.info("[{}] {} [{}] 进行中：{} 行 / {} 页，已用 {}（约 {} 行/秒），游标 {}",
                taskId(), jobName(), paramsDesc, total, pageNo, formatDuration(elapsed), rate(total, elapsed),
                Arrays.toString(cursor));
    }

    private static long rate(long rows, long elapsedMs) {
        return elapsedMs <= 0 ? 0 : rows * 1000L / elapsedMs;
    }

    private static String formatDuration(long ms) {
        long seconds = Math.max(0, ms) / 1000L;
        long h = seconds / 3600;
        long m = (seconds % 3600) / 60;
        long s = seconds % 60;
        if (h > 0) {
            return h + " 小时 " + m + " 分 " + s + " 秒";
        }
        if (m > 0) {
            return m + " 分 " + s + " 秒";
        }
        return s + " 秒";
    }
}

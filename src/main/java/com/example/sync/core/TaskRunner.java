package com.example.sync.core;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

import javax.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import com.example.sync.config.SyncProperties;
import com.example.sync.job.JobGraph;
import com.example.sync.job.TableSyncJob;

/**
 * 任务执行器：调度线程与运维接口的唯一入口。
 *
 * <h3>执行模型</h3>
 * <ul>
 *   <li><b>任务之间完全独立</b>：每个任务有自己的锁、自己的目标日期、自己的失败统计，
 *       一个任务失败不会影响另一个；</li>
 *   <li><b>任务内部按表链顺序执行</b>：顺序由 {@link TaskPlanner} 在启动时用拓扑排序算好；</li>
 *   <li><b>上游失败 → 下游跳过</b>：避免写出"没有父记录"的明细数据。</li>
 * </ul>
 *
 * <h3>三项运维保障</h3>
 * <ol>
 *   <li><b>任务级超时</b>：到点停止后续表并释放锁。没有它的话，某个表卡住会让任务锁一直被占用，
 *       之后每天的调度都会被"上一轮还在执行"跳过，而且没人会发现；</li>
 *   <li><b>失败自动重试</b>：间隔 {@code retry-interval-seconds} 重跑整条表链，最多
 *       {@code retry-max-attempts} 次（含首次）。覆盖网络抖动、数据库重启等瞬时问题；</li>
 *   <li><b>执行记录</b>：每次尝试都落一条 {@link RunRecord}，供 {@code /ops/status} 与
 *       {@code /ops/health} 查询，不需要翻日志。</li>
 * </ol>
 *
 * <p>注意：任务锁是<b>进程内</b>的 {@link AtomicBoolean}，只适用于单机部署。
 * 如果将来要多实例，需要换成数据库行锁或调度表。
 */
@Component
public class TaskRunner {

    private static final Logger log = LoggerFactory.getLogger(TaskRunner.class);

    private final SyncProperties props;
    private final RunRecordStore store;

    /** 任务计划：key = 任务 id，顺序 = application.yml 中 tasks 的书写顺序 */
    private final Map<String, TaskPlan> plans = new LinkedHashMap<String, TaskPlan>();
    /** 任务锁：key = 任务 id，保证同一个任务不会被并发执行（重试与手工触发之间也互斥） */
    private final Map<String, AtomicBoolean> running = new ConcurrentHashMap<String, AtomicBoolean>();
    /** 重试线程：单线程即可，因为同一任务的重试是串行的 */
    private final ScheduledExecutorService retryExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "task-retry");
        t.setDaemon(true);
        return t;
    });

    /**
     * 构造期完成"装配校验"：任何配置错误都在启动时抛出，不会等到半夜跑的时候才发现。
     */
    public TaskRunner(SyncProperties props, ObjectProvider<TableSyncJob> jobsProvider, RunRecordStore store) {
        this.props = props;
        this.store = store;
        List<TableSyncJob> all = jobsProvider.orderedStream().collect(Collectors.toList());
        for (TaskPlan plan : TaskPlanner.build(props, all)) {
            plans.put(plan.getId(), plan);
            log.info("任务 {} [{}] {} -> {}，{} 张表，cron={}{}",
                    plan.getId(), plan.getName(), plan.getSourceName(), plan.getTargetName(),
                    plan.getChain().size(), plan.getCron(), plan.isEnabled() ? "" : "（已禁用）");
            log.info("  表链: {}", JobGraph.describe(plan.getChain()));
        }
    }

    /** 所有任务（含禁用），供 /ops/tasks、/ops/status、/ops/health 使用 */
    public List<TaskPlan> plans() {
        return new ArrayList<TaskPlan>(plans.values());
    }

    public TaskPlan plan(String taskId) {
        return plans.get(taskId);
    }

    /**
     * 按任务 id 执行。
     *
     * @param taskId    任务 id
     * @param overrides 临时覆盖的任务参数（可为 null）；会叠加在任务自带 params 之上
     */
    public String run(String taskId, Map<String, Object> overrides) {
        TaskPlan plan = plans.get(taskId);
        if (plan == null) {
            return "未知的任务: " + taskId + "，可选: " + plans.keySet();
        }
        return run(plan, overrides, 1);
    }

    /** 手工触发入口（/ops/run 走这里） */
    public String run(TaskPlan plan, Map<String, Object> overrides) {
        return run(plan, overrides, 1);
    }

    /**
     * 真正执行一次任务。
     *
     * @param attempt 第几次尝试，从 1 开始；重试时递增，会写进执行记录
     */
    private String run(TaskPlan plan, Map<String, Object> overrides, int attempt) {
        final String taskId = plan.getId();

        // 1) 抢任务锁：重试线程与手工触发可能同时到达，只有一个能进
        AtomicBoolean flag = running.get(taskId);
        if (flag == null) {
            running.putIfAbsent(taskId, new AtomicBoolean(false));
            flag = running.get(taskId);
        }
        if (!flag.compareAndSet(false, true)) {
            String msg = "任务 " + taskId + " 上一轮仍在执行，本轮跳过";
            log.warn(msg);
            return msg;
        }

        final long begin = System.currentTimeMillis();
        // 2) 合并参数：任务配置的 params + 本次临时覆盖（/ops/run 传进来的）
        //    参数是自由 Map，框架不解释含义，原样交给各 Job
        final Map<String, Object> params = mergeParams(plan.getParams(), overrides);
        // 3) 截止时间：0 表示不限
        final long deadline = props.getTaskTimeoutMinutes() > 0
                ? begin + props.getTaskTimeoutMinutes() * 60_000L
                : Long.MAX_VALUE;

        List<String> ok = new ArrayList<String>();
        List<String> failed = new ArrayList<String>();
        List<String> skipped = new ArrayList<String>();
        // 失败或被跳过的表 id：下游据此判断是否要跳
        Set<String> broken = new HashSet<String>();
        long rows = 0;
        boolean timedOut = false;
        String firstError = null;

        try {
            // 4) 按拓扑顺序逐表执行
            for (TableSyncJob job : plan.getChain()) {
                // 4.1 超时：不再开始新的表，剩下的全部跳过
                if (System.currentTimeMillis() > deadline) {
                    timedOut = true;
                    skipped.add(job.id());
                    broken.add(job.id());
                    log.error("[{}] 任务已超时，跳过 {}", taskId, job.id());
                    continue;
                }
                // 4.2 依赖检查：上游失败或被跳过，本表也跳过（避免孤儿数据）
                String badDep = firstBrokenDep(job, broken);
                if (badDep != null) {
                    skipped.add(job.id());
                    broken.add(job.id());
                    log.warn("[{}] 跳过 {}：上游 {} 未成功", taskId, job.id(), badDep);
                    continue;
                }
                // 4.3 执行单表同步；单表失败不影响后续没有依赖关系的表
                try {
                    long n = job.sync(params, deadline);
                    rows += n;
                    ok.add(job.id() + "=" + n);
                } catch (TaskTimeoutException e) {
                    timedOut = true;
                    broken.add(job.id());
                    failed.add(job.id() + ": " + e.getMessage());
                    if (firstError == null) {
                        firstError = e.getMessage();
                    }
                    log.error("[{}] 同步单元超时 {}", taskId, job.jobName(), e);
                } catch (Exception e) {
                    broken.add(job.id());
                    failed.add(job.id() + ": " + e.getMessage());
                    if (firstError == null) {
                        firstError = e.getMessage();
                    }
                    log.error("[{}] 同步单元失败 {}", taskId, job.jobName(), e);
                }
            }
        } finally {
            // 5) 无论成败都要释放锁，否则后续调度会被永久跳过
            flag.set(false);
        }

        // 6) 落执行记录（失败不影响同步结果，RunRecordStore 内部已吞掉 IO 异常）
        String status = status(timedOut, ok, failed, skipped);
        RunRecord record = new RunRecord();
        record.setTaskId(taskId);
        record.setTaskName(plan.getName());
        record.setRunDate(LocalDate.now());
        record.setAttempt(attempt);
        record.setParams(params);
        record.setStatus(status);
        record.setStartTime(begin);
        record.setEndTime(System.currentTimeMillis());
        record.setDurationMs(record.getEndTime() - begin);
        record.setSuccessTables(ok.size());
        record.setFailedTables(failed.size());
        record.setSkippedTables(skipped.size());
        record.setRows(rows);
        record.setError(truncate(firstError));
        store.append(record);

        // 7) 汇总日志：成功用 INFO，非成功用 ERROR，便于 grep
        String msg = String.format("任务 %s 参数[%s] 完成（第 %d 次）：状态 %s，成功 %d / 失败 %d / 跳过 %d / 共 %d 行 %s",
                taskId, TaskParams.describe(params), attempt, status, ok.size(), failed.size(), skipped.size(), rows,
                detail(ok, failed, skipped));
        if (RunRecord.SUCCESS.equals(status)) {
            log.info(msg);
        } else {
            log.error(msg);
        }

        // 8) 非成功则安排重试
        scheduleRetryIfNeeded(plan, overrides, attempt, status);
        return msg;
    }

    /**
     * 失败重试：只有非 SUCCESS 才重试，且不超过上限。
     * <p>重试是"整条表链重跑"，因为目标端 MERGE 幂等，重复不会产生脏数据。
     */
    private void scheduleRetryIfNeeded(final TaskPlan plan, final Map<String, Object> overrides,
                                       int attempt, String status) {
        if (RunRecord.SUCCESS.equals(status)) {
            return;
        }
        int max = Math.max(1, props.getRetryMaxAttempts());
        if (attempt >= max) {
            log.error("任务 {} 已重试到上限（{} 次），停止重试；状态 {}", plan.getId(), max, status);
            return;
        }
        int delay = Math.max(1, props.getRetryIntervalSeconds());
        log.warn("任务 {} 状态 {}，{} 秒后重试（第 {} 次）", plan.getId(), status, delay, attempt + 1);
        retryExecutor.schedule(new Runnable() {
            @Override
            public void run() {
                try {
                    // 显式用 TaskRunner.this：匿名 Runnable 自己的 run() 是空参方法
                    TaskRunner.this.run(plan, overrides, attempt + 1);
                } catch (Exception e) {
                    log.error("任务 {} 重试异常", plan.getId(), e);
                }
            }
        }, delay, TimeUnit.SECONDS);
    }

    /**
     * 状态判定：
     * <ul>
     *   <li>超时 → TIMEOUT</li>
     *   <li>有失败且有成功 → PARTIAL；全失败 → FAILED</li>
     *   <li>无失败但有跳过 → PARTIAL（有表没跑）</li>
     *   <li>否则 → SUCCESS</li>
     * </ul>
     */
    private static String status(boolean timedOut, List<String> ok, List<String> failed, List<String> skipped) {
        if (timedOut) {
            return RunRecord.TIMEOUT;
        }
        if (!failed.isEmpty()) {
            return ok.isEmpty() ? RunRecord.FAILED : RunRecord.PARTIAL;
        }
        if (!skipped.isEmpty()) {
            return RunRecord.PARTIAL;
        }
        return RunRecord.SUCCESS;
    }

    /** 任务自带参数 + 本次覆盖；覆盖值为 null 的键不生效 */
    private static Map<String, Object> mergeParams(Map<String, Object> base, Map<String, Object> overrides) {
        Map<String, Object> merged = new LinkedHashMap<String, Object>();
        if (base != null) {
            merged.putAll(base);
        }
        if (overrides != null) {
            for (Map.Entry<String, Object> e : overrides.entrySet()) {
                if (e.getValue() != null) {
                    merged.put(e.getKey(), e.getValue());
                }
            }
        }
        return merged;
    }

    /** 返回第一个失败的依赖 id；没有则返回 null */
    private static String firstBrokenDep(TableSyncJob job, Set<String> broken) {
        for (String dep : job.dependsOn()) {
            if (broken.contains(dep)) {
                return dep;
            }
        }
        return null;
    }

    private static String detail(List<String> ok, List<String> failed, List<String> skipped) {
        StringBuilder sb = new StringBuilder();
        if (!ok.isEmpty()) {
            sb.append("成功:").append(ok);
        }
        if (!failed.isEmpty()) {
            sb.append(" 失败:").append(failed);
        }
        if (!skipped.isEmpty()) {
            sb.append(" 跳过:").append(skipped);
        }
        return sb.toString();
    }

    /** 执行记录里的错误摘要不能无限长，截断到 500 字符 */
    private static String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= 500 ? s : s.substring(0, 500);
    }

    /** 应用关闭时停止重试线程（正在跑的同步任务不保证优雅结束） */
    @PreDestroy
    public void shutdown() {
        retryExecutor.shutdownNow();
    }
}

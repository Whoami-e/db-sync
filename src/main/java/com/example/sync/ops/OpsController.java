package com.example.sync.ops;

import java.io.IOException;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

import javax.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.sync.config.DynamicCronConfig;
import com.example.sync.config.SyncProperties;
import com.example.sync.core.RunRecord;
import com.example.sync.core.RunRecordStore;
import com.example.sync.core.TaskParams;
import com.example.sync.core.TaskPlan;
import com.example.sync.core.TaskRunner;
import com.example.sync.job.TableSyncJob;

/**
 * 运维接口。默认只监听 127.0.0.1（见 server.address），因为这些接口没有鉴权。
 *
 * <h3>接口一览</h3>
 * <table border="1">
 *   <tr><th>方法</th><th>路径</th><th>说明</th></tr>
 *   <tr><td>GET</td><td>/ops/tasks</td><td>任务清单：源/目标/表链/cron/是否启用</td></tr>
 *   <tr><td>GET</td><td>/ops/status</td><td>每个任务最近一次执行结果</td></tr>
 *   <tr><td>GET</td><td>/ops/health</td><td>全部成功 200，否则 503（可接 HTTP 监控）</td></tr>
 *   <tr><td>GET</td><td>/ops/cron</td><td>各任务当前 cron</td></tr>
 *   <tr><td>POST</td><td>/ops/cron?task=&amp;expr=</td><td>运行时改 cron，落盘 conf/cron-&lt;task&gt;.txt</td></tr>
 *   <tr><td>POST</td><td>/ops/run?task=&amp;date=</td><td>手工触发 / 补数（异步执行）</td></tr>
 * </table>
 *
 * <p>为什么 /ops/run 是异步的：一次同步可能跑几十分钟，HTTP 会超时。
 * 这里提交到单线程执行器后立即返回，执行结果请查 /ops/status。
 */
@RestController
@RequestMapping("/ops")
public class OpsController {

    private static final Logger log = LoggerFactory.getLogger(OpsController.class);

    private final DynamicCronConfig cronConfig;
    private final TaskRunner runner;
    private final RunRecordStore store;
    private final SyncProperties props;

    /** 手工触发的执行器：单线程，避免同时触发多个任务把连接池打满 */
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ops-run");
        t.setDaemon(true);
        return t;
    });

    public OpsController(DynamicCronConfig cronConfig, TaskRunner runner,
                         RunRecordStore store, SyncProperties props) {
        this.cronConfig = cronConfig;
        this.runner = runner;
        this.store = store;
        this.props = props;
    }

    /**
     * 任务清单。用于确认装配是否符合预期（表链顺序、cron、启用状态）。
     */
    @GetMapping("/tasks")
    public List<Map<String, Object>> tasks() {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        Map<String, String> crons = cronConfig.current();
        for (TaskPlan plan : runner.plans()) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", plan.getId());
            m.put("name", plan.getName());
            m.put("source", plan.getSourceName());
            m.put("target", plan.getTargetName());
            m.put("enabled", Boolean.valueOf(plan.isEnabled()));
            m.put("cron", crons.containsKey(plan.getId()) ? crons.get(plan.getId()) : plan.getCron());
            m.put("params", plan.getParams());
            m.put("tables", plan.getChain().stream().map(TableSyncJob::id).collect(Collectors.toList()));
            list.add(m);
        }
        return list;
    }

    /**
     * 每个任务最近一次执行结果。
     * <p>状态取值：SUCCESS / PARTIAL / FAILED / TIMEOUT / NEVER（从未执行）。
     * 数据来自执行记录（进程重启后仍能读到当天的记录）。
     */
    @GetMapping("/status")
    public List<Map<String, Object>> status() {
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        for (TaskPlan plan : runner.plans()) {
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("task", plan.getId());
            m.put("name", plan.getName());
            m.put("enabled", Boolean.valueOf(plan.isEnabled()));
            RunRecord r = store.latestOf(plan.getId());
            if (r == null) {
                m.put("status", "NEVER");
            } else {
                m.put("status", r.getStatus());
                m.put("runDate", r.getRunDate());
                m.put("params", r.getParams());
                m.put("attempt", Integer.valueOf(r.getAttempt()));
                m.put("endTime", Long.valueOf(r.getEndTime()));
                m.put("durationMs", Long.valueOf(r.getDurationMs()));
                m.put("rows", Long.valueOf(r.getRows()));
                m.put("error", r.getError());
            }
            list.add(m);
        }
        return list;
    }

    /**
     * 健康检查：所有启用任务最近一次都成功 → 200；否则 503。
     *
     * <p>三种不健康的情况：
     * <ol>
     *   <li>从未执行过；</li>
     *   <li>最近一次状态是 FAILED 或 TIMEOUT；</li>
     *   <li>最近一次成功时间距今超过 {@code health-max-stale-hours}（说明今天根本没跑）。</li>
     * </ol>
     *
     * <p>没有短信/邮件通道时，这个接口就是"告警出口"：
     * 任何 HTTP 监控、Zabbix、计划任务里的 curl 都能据此判断。
     */
    @GetMapping("/health")
    public ResponseEntity<Map<String, Object>> health() {
        long now = System.currentTimeMillis();
        long staleMs = Math.max(1, props.getHealthMaxStaleHours()) * 3600_000L;
        List<String> problems = new ArrayList<String>();

        for (TaskPlan plan : runner.plans()) {
            if (!plan.isEnabled()) {
                continue;
            }
            RunRecord r = store.latestOf(plan.getId());
            if (r == null) {
                problems.add(plan.getId() + ": 尚未执行");
                continue;
            }
            if (RunRecord.FAILED.equals(r.getStatus()) || RunRecord.TIMEOUT.equals(r.getStatus())) {
                problems.add(plan.getId() + ": " + r.getStatus() + " @" + r.getRunDate()
                        + (r.getError() == null ? "" : " " + r.getError()));
            } else if (now - r.getEndTime() > staleMs) {
                problems.add(plan.getId() + ": 已超过 " + props.getHealthMaxStaleHours() + " 小时没有成功记录");
            }
        }

        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("ok", Boolean.valueOf(problems.isEmpty()));
        body.put("problems", problems);
        body.put("checkedAt", Long.valueOf(now));
        return problems.isEmpty() ? ResponseEntity.ok(body) : ResponseEntity.status(503).body(body);
    }

    /** 各任务当前 cron（只包含已启用的任务） */
    @GetMapping("/cron")
    public Map<String, String> cron() {
        return cronConfig.current();
    }

    /**
     * 运行时修改某个任务的 cron。
     * <p>改动会落盘到 {@code conf/cron-<taskId>.txt}，重启后仍然生效；
     * 非法表达式会被 CronTrigger 直接拒绝，不会影响当前配置。
     */
    @PostMapping("/cron")
    public String updateCron(@RequestParam String task, @RequestParam String expr) throws IOException {
        cronConfig.update(task, expr);
        return task + " cron = " + expr;
    }

    /**
     * 手工触发 / 补数，异步入队后立即返回。
     *
     * <p>{@code date} 会作为参数 {@code targetDate} 覆盖到任务参数上；
     * 只有把 {@code targetDate} 当作业务日期的任务才会受影响。
     *
     * @param task 任务 id；为空表示全部启用的任务
     * @param date 业务日期；支持 2026-11-20 / T / T-1；为空表示用任务自己的 params
     */
    @PostMapping("/run")
    public String run(@RequestParam(required = false) String task,
                      @RequestParam(required = false) String date) {
        final Map<String, Object> overrides = new LinkedHashMap<String, Object>();
        if (date != null && !date.trim().isEmpty()) {
            // 在请求线程里先校验，格式不对直接 400，不要让错误跑到后台任务里
            overrides.put(TaskParams.TARGET_DATE, TaskParams.resolveDate(date.trim(), "date").toString());
        }
        final Map<String, Object> finalOverrides = overrides.isEmpty() ? null : overrides;
        final String who = (task == null || task.trim().isEmpty()) ? null : task;
        executor.submit(() -> {
            if (who != null) {
                runner.run(who, finalOverrides);
                return;
            }
            for (TaskPlan plan : runner.plans()) {
                if (plan.isEnabled()) {
                    runner.run(plan, finalOverrides);
                }
            }
        });
        return "已提交后台执行: " + (who == null ? "全部启用任务" : who)
                + (finalOverrides == null ? "，使用任务自带参数" : "，覆盖参数 " + finalOverrides)
                + "（结果查 /ops/status）";
    }

    /** 参数错误统一返回 400，而不是 500 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<String> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(e.getMessage());
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdown();
        log.info("ops 执行器已停止");
    }
}

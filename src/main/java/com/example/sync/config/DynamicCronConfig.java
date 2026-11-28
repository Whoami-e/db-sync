package com.example.sync.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import javax.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.scheduling.support.CronTrigger;

import com.example.sync.core.TaskPlan;
import com.example.sync.core.TaskRunner;

/**
 * 每个任务一个 Trigger（不是每个源），运行时可改 cron。
 * @Scheduled 的表达式启动期固定，所以用 SchedulingConfigurer + 自定义 Trigger：
 * 每次计算下次执行时间才读当前表达式，改完立即生效且不打断正在跑的任务。
 * 禁用的任务不注册调度。
 */
@Configuration
public class DynamicCronConfig implements SchedulingConfigurer {

    private static final Logger log = LoggerFactory.getLogger(DynamicCronConfig.class);

    private final TaskRunner runner;
    private final Path storeDir;
    /** 只有已启用、已注册调度的任务 */
    private final Map<String, AtomicReference<String>> crons = new LinkedHashMap<String, AtomicReference<String>>();
    private ThreadPoolTaskScheduler scheduler;

    public DynamicCronConfig(SyncProperties props, TaskRunner runner) throws IOException {
        this.runner = runner;
        this.storeDir = Paths.get(props.getCronStore());
        Files.createDirectories(storeDir);

        for (TaskPlan plan : runner.plans()) {
            if (!plan.isEnabled()) {
                log.info("任务 {} 已禁用，不注册调度", plan.getId());
                continue;
            }
            String expr = load(plan.getId(), plan.getCron());
            new CronTrigger(expr); // 启动即校验
            crons.put(plan.getId(), new AtomicReference<String>(expr));
            log.info("任务 {} 调度 cron = {}", plan.getId(), expr);
        }
    }

    private String load(String taskId, String fallback) throws IOException {
        Path f = storeDir.resolve("cron-" + taskId + ".txt");
        if (Files.exists(f)) {
            String s = new String(Files.readAllBytes(f), StandardCharsets.UTF_8).trim();
            if (!s.isEmpty()) {
                return s;
            }
        }
        return fallback;
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(Math.max(2, crons.size()));
        scheduler.setThreadNamePrefix("sync-cron-");
        scheduler.initialize();
        registrar.setTaskScheduler(scheduler);

        for (Map.Entry<String, AtomicReference<String>> e : crons.entrySet()) {
            final String taskId = e.getKey();
            final AtomicReference<String> expr = e.getValue();
            registrar.addTriggerTask(
                    new Runnable() {
                        @Override
                        public void run() {
                            runner.run(taskId, null);
                        }
                    },
                    // Spring 5.3：Trigger 的抽象方法是 Date nextExecutionTime(TriggerContext)
                    new org.springframework.scheduling.Trigger() {
                        @Override
                        public java.util.Date nextExecutionTime(
                                org.springframework.scheduling.TriggerContext ctx) {
                            return new CronTrigger(expr.get()).nextExecutionTime(ctx);
                        }
                    });
        }
    }

    public Map<String, String> current() {
        Map<String, String> m = new LinkedHashMap<String, String>();
        for (Map.Entry<String, AtomicReference<String>> e : crons.entrySet()) {
            m.put(e.getKey(), e.getValue().get());
        }
        return m;
    }

    public synchronized String update(String taskId, String expr) throws IOException {
        AtomicReference<String> ref = crons.get(taskId);
        if (ref == null) {
            throw new IllegalArgumentException("任务不存在或已禁用: " + taskId + "，可改的: " + crons.keySet());
        }
        new CronTrigger(expr); // 非法表达式直接抛，不污染当前配置
        ref.set(expr);
        Files.write(storeDir.resolve("cron-" + taskId + ".txt"), expr.getBytes(StandardCharsets.UTF_8));
        log.info("任务 {} 的 cron 已更新为 {}", taskId, expr);
        return expr;
    }

    @PreDestroy
    public void shutdown() {
        if (scheduler != null) {
            scheduler.shutdown();
        }
    }
}

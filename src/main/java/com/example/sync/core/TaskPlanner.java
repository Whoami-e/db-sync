package com.example.sync.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.example.sync.config.SyncProperties;
import com.example.sync.job.JobGraph;
import com.example.sync.job.TableSyncJob;

/**
 * 把零散的 Job 组装成任务：
 *   1) 每个 Job 必须声明 taskId，且任务必须在 sync.tasks 里存在；
 *   2) 同一个任务里的表必须同源同目标；
 *   3) 任务内按 dependsOn 拓扑排序。
 * 任何一条不满足都在启动期抛异常，不会等到半夜跑的时候才发现。
 */
public final class TaskPlanner {

    private TaskPlanner() {
    }

    public static List<TaskPlan> build(SyncProperties props, List<TableSyncJob> jobs) {
        Map<String, List<TableSyncJob>> byTask = new LinkedHashMap<String, List<TableSyncJob>>();
        for (TableSyncJob job : jobs) {
            String taskId = job.taskId();
            if (taskId == null || taskId.trim().isEmpty()) {
                throw new IllegalStateException("job " + job.id() + " 未声明 taskId");
            }
            if (!props.getTasks().containsKey(taskId)) {
                throw new IllegalStateException("job " + job.id() + " 指向未定义的任务: " + taskId
                        + "，请在 sync.tasks 下补上（已有: " + props.getTasks().keySet() + "）");
            }
            List<TableSyncJob> list = byTask.get(taskId);
            if (list == null) {
                list = new ArrayList<TableSyncJob>();
                byTask.put(taskId, list);
            }
            list.add(job);
        }

        List<TaskPlan> plans = new ArrayList<TaskPlan>();
        for (Map.Entry<String, SyncProperties.Task> e : props.getTasks().entrySet()) {
            String taskId = e.getKey();
            SyncProperties.Task task = e.getValue();
            List<TableSyncJob> chain = byTask.get(taskId);
            if (chain == null || chain.isEmpty()) {
                // 声明了任务但没有任何表，说明配置写漏了，直接失败更安全
                throw new IllegalStateException("任务 " + taskId + " 没有任何表，请检查 Job 的 taskId 是否写对");
            }

            String source = chain.get(0).sourceName();
            String target = chain.get(0).targetName();
            for (TableSyncJob job : chain) {
                if (job.sourceName() != null && !source.equals(job.sourceName())) {
                    throw new IllegalStateException("任务 " + taskId + " 内混用了不同源: "
                            + job.id() + " -> " + job.sourceName() + "，任务源是 " + source);
                }
                if (job.targetName() != null && !target.equals(job.targetName())) {
                    throw new IllegalStateException("任务 " + taskId + " 内混用了不同目标: "
                            + job.id() + " -> " + job.targetName() + "，任务目标是 " + target);
                }
            }
            if (!props.getSources().containsKey(source)) {
                throw new IllegalStateException("任务 " + taskId + " 的源不存在: " + source);
            }
            if (!props.getTargets().containsKey(target)) {
                throw new IllegalStateException("任务 " + taskId + " 的目标不存在: " + target);
            }

            List<TableSyncJob> ordered = JobGraph.sort(chain);
            String name = task.getName() == null || task.getName().trim().isEmpty() ? taskId : task.getName();
            plans.add(new TaskPlan(taskId, name, source, target,
                    props.cronOf(task), TaskParams.copyOf(task.getParams()), task.isEnabled(), ordered));
        }
        return plans;
    }
}

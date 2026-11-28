package com.example.sync.core;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import com.example.sync.job.TableSyncJob;

/** 一个任务的运行时定义：调度参数 + 已排好序的表链。 */
public final class TaskPlan {

    private final String id;
    private final String name;
    private final String sourceName;
    private final String targetName;
    private final String cron;
    /** 任务参数：自由 Map，由各 Job 解释 */
    private final Map<String, Object> params;
    private final boolean enabled;
    private final List<TableSyncJob> chain;

    public TaskPlan(String id, String name, String sourceName, String targetName,
                    String cron, Map<String, Object> params, boolean enabled, List<TableSyncJob> chain) {
        this.id = id;
        this.name = name;
        this.sourceName = sourceName;
        this.targetName = targetName;
        this.cron = cron;
        this.params = params == null ? Collections.<String, Object>emptyMap() : params;
        this.enabled = enabled;
        this.chain = Collections.unmodifiableList(chain);
    }

    public String getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getSourceName() {
        return sourceName;
    }

    public String getTargetName() {
        return targetName;
    }

    public String getCron() {
        return cron;
    }

    public Map<String, Object> getParams() {
        return params;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public List<TableSyncJob> getChain() {
        return chain;
    }

    @Override
    public String toString() {
        return id + "(" + name + ": " + sourceName + "->" + targetName + ", " + chain.size() + " 表)";
    }
}

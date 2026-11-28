package com.example.sync.job;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 一个"同步单元"：把一张源表的某批数据合并到目标表。
 *
 * <p>参数：{@link #sync} 接收任务级参数 Map（来自 {@code sync.tasks.<id>.params}），
 * 键名与含义由具体 Job 自己决定——框架不解释。例如：
 * <pre>
 * params:
 *   targetDate: "T-1"     # 由 Job 自己解析成业务日期
 *   batchSize: 500        # 由 Job 自己决定要不要用
 * </pre>
 */
public interface TableSyncJob {

    /** 所属任务 id（对应 sync.tasks 下的 key） */
    String taskId();

    /** 单元 id，任务内唯一；也是依赖关系里的引用名 */
    String id();

    /** 人类可读名称，写日志用 */
    String jobName();

    /** 源库名（对应 sync.sources 下的 key） */
    String sourceName();

    /** 目标库名（对应 sync.targets 下的 key） */
    String targetName();

    /** 依赖的单元 id；空表示没有前置 */
    default List<String> dependsOn() {
        return Collections.emptyList();
    }

    /**
     * 执行同步。
     *
     * @param params       任务参数（只读）
     * @param deadlineMillis 截止时间（epoch ms），到点应尽快中止
     * @return 处理行数
     */
    long sync(Map<String, Object> params, long deadlineMillis);
}

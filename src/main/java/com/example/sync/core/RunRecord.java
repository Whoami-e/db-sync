package com.example.sync.core;

import java.time.LocalDate;
import java.util.Map;

/**
 * 一次执行记录。以 NDJSON 追加到 conf/runs/<taskId>/<date>.ndjson，
 * 一行一次尝试（重试会多一行），保留最近 N 天。
 */
public class RunRecord {

    public static final String SUCCESS = "SUCCESS";
    public static final String PARTIAL = "PARTIAL";
    public static final String FAILED = "FAILED";
    public static final String TIMEOUT = "TIMEOUT";

    private String taskId;
    private String taskName;
    /** 执行日期（不是业务日期；业务参数在 params 里，由任务自己决定） */
    private LocalDate runDate;
    private int attempt;
    private String status;
    private long startTime;
    private long endTime;
    private long durationMs;
    private int successTables;
    private int failedTables;
    private int skippedTables;
    private long rows;
    /** 本次执行使用的任务参数快照 */
    private Map<String, Object> params;
    private String error;

    public String getTaskId() {
        return taskId;
    }

    public void setTaskId(String taskId) {
        this.taskId = taskId;
    }

    public String getTaskName() {
        return taskName;
    }

    public void setTaskName(String taskName) {
        this.taskName = taskName;
    }

    public LocalDate getRunDate() {
        return runDate;
    }

    public void setRunDate(LocalDate runDate) {
        this.runDate = runDate;
    }

    public int getAttempt() {
        return attempt;
    }

    public void setAttempt(int attempt) {
        this.attempt = attempt;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public long getStartTime() {
        return startTime;
    }

    public void setStartTime(long startTime) {
        this.startTime = startTime;
    }

    public long getEndTime() {
        return endTime;
    }

    public void setEndTime(long endTime) {
        this.endTime = endTime;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public void setDurationMs(long durationMs) {
        this.durationMs = durationMs;
    }

    public int getSuccessTables() {
        return successTables;
    }

    public void setSuccessTables(int successTables) {
        this.successTables = successTables;
    }

    public int getFailedTables() {
        return failedTables;
    }

    public void setFailedTables(int failedTables) {
        this.failedTables = failedTables;
    }

    public int getSkippedTables() {
        return skippedTables;
    }

    public void setSkippedTables(int skippedTables) {
        this.skippedTables = skippedTables;
    }

    public long getRows() {
        return rows;
    }

    public void setRows(long rows) {
        this.rows = rows;
    }

    public Map<String, Object> getParams() {
        return params;
    }

    public void setParams(Map<String, Object> params) {
        this.params = params;
    }

    public String getError() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }
}

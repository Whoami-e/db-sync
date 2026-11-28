package com.example.sync.core;

/** 任务超过配置的超时时间 */
public class TaskTimeoutException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public TaskTimeoutException(String message) {
        super(message);
    }
}

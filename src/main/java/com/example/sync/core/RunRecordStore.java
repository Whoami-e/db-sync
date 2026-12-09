package com.example.sync.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.sync.config.SyncProperties;

/**
 * 执行记录：不用数据库，落 NDJSON。
 *   conf/runs/<taskId>/<yyyy-MM-dd>.ndjson
 * 一行一次尝试，最后一次即最新状态；启动和每次写入后清理过期文件。
 */
@Component
public class RunRecordStore {

    private static final Logger log = LoggerFactory.getLogger(RunRecordStore.class);

    private final Path root;
    private final ObjectMapper mapper;
    private final int retentionDays;
    /** 最近一次记录，供 /ops/status 与 /ops/health 直接读，避免每次读盘 */
    private final Map<String, RunRecord> latest = new ConcurrentHashMap<String, RunRecord>();

    public RunRecordStore(SyncProperties props, ObjectMapper mapper) {
        this.root = Paths.get(props.getRunLogDir());
        this.mapper = mapper;
        this.retentionDays = Math.max(1, props.getRunLogRetentionDays());
        try {
            Files.createDirectories(root);
        } catch (IOException e) {
            log.warn("创建执行记录目录失败: {}", root, e);
        }
        cleanup();
    }

    public void append(RunRecord record) {
        try {
            Path file = file(record.getTaskId(), record.getRunDate());
            Files.createDirectories(file.getParent());
            String line = mapper.writeValueAsString(record) + System.lineSeparator();
            Files.write(file, line.getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            latest.put(record.getTaskId(), record);
        } catch (IOException e) {
            // 记录失败不能影响同步本身
            log.error("写执行记录失败: task={}, runDate={}", record.getTaskId(), record.getRunDate(), e);
        }
    }

    public RunRecord latestOf(String taskId) {
        return latest.get(taskId);
    }

    /**
     * 读取某个任务最近 N 条执行记录（跨天，按开始时间倒序）。
     * <p>执行记录是 NDJSON、一天一个文件；保留 30 天、每天几条，全量读入排序的开销可以忽略。
     */
    public List<RunRecord> list(String taskId, int limit) {
        Path dir = root.resolve(taskId);
        if (!Files.isDirectory(dir)) {
            return Collections.emptyList();
        }
        List<RunRecord> all = new ArrayList<RunRecord>();
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(p -> p.getFileName().toString().endsWith(".ndjson"))
                    .forEach(p -> readInto(p, all));
        } catch (IOException e) {
            log.warn("读取执行记录目录失败: {}", dir, e);
        }
        all.sort(Comparator.comparingLong(RunRecord::getStartTime).reversed());
        return all.size() > limit ? all.subList(0, limit) : all;
    }

    private void readInto(Path file, List<RunRecord> into) {
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (!line.trim().isEmpty()) {
                    into.add(mapper.readValue(line, RunRecord.class));
                }
            }
        } catch (IOException e) {
            log.warn("读取执行记录失败: {}", file, e);
        }
    }

    /** 读指定执行日期的最后一次尝试（进程重启后也能查到） */
    public RunRecord latestOf(String taskId, LocalDate date) {
        Path file = file(taskId, date);
        if (!Files.exists(file)) {
            return null;
        }
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = lines.size() - 1; i >= 0; i--) {
                String line = lines.get(i).trim();
                if (!line.isEmpty()) {
                    return mapper.readValue(line, RunRecord.class);
                }
            }
        } catch (IOException e) {
            log.warn("读执行记录失败: {}", file, e);
        }
        return null;
    }

    public void cleanup() {
        if (!Files.exists(root)) {
            return;
        }
        long cutoff = Instant.now().minus(retentionDays, ChronoUnit.DAYS).toEpochMilli();
        try (Stream<Path> files = Files.walk(root)) {
            List<Path> expired = files.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".ndjson"))
                    .filter(p -> {
                        try {
                            return Files.getLastModifiedTime(p).toMillis() < cutoff;
                        } catch (IOException e) {
                            return false;
                        }
                    })
                    .collect(Collectors.toList());
            for (Path p : expired) {
                Files.deleteIfExists(p);
            }
            if (!expired.isEmpty()) {
                log.info("清理过期执行记录 {} 个（保留 {} 天）", expired.size(), retentionDays);
            }
        } catch (IOException e) {
            log.warn("清理执行记录失败", e);
        }
    }

    private Path file(String taskId, LocalDate date) {
        return root.resolve(taskId).resolve(date + ".ndjson");
    }
}

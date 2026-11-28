package com.example.sync;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.example.sync.config.SyncProperties;
import com.example.sync.core.RunRecord;
import com.example.sync.core.RunRecordStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

class RunRecordStoreTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 20);

    private static RunRecordStore store(Path dir, ObjectMapper mapper) {
        SyncProperties props = new SyncProperties();
        props.setRunLogDir(dir.toString());
        props.setRunLogRetentionDays(30);
        return new RunRecordStore(props, mapper);
    }

    private static ObjectMapper mapper() {
        ObjectMapper m = new ObjectMapper();
        m.registerModule(new JavaTimeModule());
        return m;
    }

    private static RunRecord record(String status, int attempt) {
        RunRecord r = new RunRecord();
        r.setTaskId("order-migration");
        r.setTaskName("订单迁移");
        r.setRunDate(DAY);
        r.setParams(java.util.Collections.<String, Object>singletonMap("targetDate", "2026-11-20"));
        r.setAttempt(attempt);
        r.setStatus(status);
        r.setStartTime(1_000L);
        r.setEndTime(2_000L);
        r.setDurationMs(1_000L);
        r.setSuccessTables(2);
        r.setRows(3);
        return r;
    }

    @Test
    void appends_each_attempt_and_latest_is_last(@TempDir Path dir) throws Exception {
        RunRecordStore s = store(dir, mapper());

        s.append(record(RunRecord.FAILED, 1));
        s.append(record(RunRecord.SUCCESS, 2));

        assertThat(s.latestOf("order-migration").getAttempt()).isEqualTo(2);
        assertThat(s.latestOf("order-migration").getStatus()).isEqualTo(RunRecord.SUCCESS);
        assertThat(s.latestOf("order-migration").getParams()).containsEntry("targetDate", "2026-11-20");

        Path file = dir.resolve("order-migration").resolve("2026-11-20.ndjson");
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0)).contains("\"FAILED\"");
        assertThat(lines.get(1)).contains("\"SUCCESS\"");
    }

    @Test
    void latest_by_date_survives_restart(@TempDir Path dir) {
        RunRecordStore first = store(dir, mapper());
        first.append(record(RunRecord.PARTIAL, 1));

        // 模拟重启：新实例没有内存缓存
        RunRecordStore second = store(dir, mapper());
        RunRecord r = second.latestOf("order-migration", DAY);

        assertThat(r).isNotNull();
        assertThat(r.getStatus()).isEqualTo(RunRecord.PARTIAL);
    }

    @Test
    void cleanup_removes_expired_files(@TempDir Path dir) throws Exception {
        Path taskDir = dir.resolve("order-migration");
        Files.createDirectories(taskDir);
        Path old = taskDir.resolve("2020-01-01.ndjson");
        Files.write(old, "{}".getBytes(StandardCharsets.UTF_8));
        Files.setLastModifiedTime(old,
                java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 40L * 24 * 3600 * 1000));

        store(dir, mapper()); // 构造时 cleanup

        assertThat(Files.exists(old)).isFalse();
    }
}

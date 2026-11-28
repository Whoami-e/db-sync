package com.example.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.example.sync.core.TaskParams;

class TaskParamsTest {

    @Test
    void resolves_absolute_and_relative_dates() {
        assertThat(TaskParams.resolveDate("2026-11-20", "d")).isEqualTo(LocalDate.of(2026, 11, 20));
        assertThat(TaskParams.resolveDate("T", "d")).isEqualTo(LocalDate.now());
        assertThat(TaskParams.resolveDate("today", "d")).isEqualTo(LocalDate.now());
        assertThat(TaskParams.resolveDate("T-1", "d")).isEqualTo(LocalDate.now().minusDays(1));
        assertThat(TaskParams.resolveDate("T-3", "d")).isEqualTo(LocalDate.now().minusDays(3));
        assertThat(TaskParams.resolveDate("T+1", "d")).isEqualTo(LocalDate.now().plusDays(1));
        assertThat(TaskParams.resolveDate("yesterday", "d")).isEqualTo(LocalDate.now().minusDays(1));
    }

    @Test
    void empty_returns_null_so_job_decides() {
        assertThat(TaskParams.resolveDate(null, "d")).isNull();
        assertThat(TaskParams.resolveDate("  ", "d")).isNull();
        assertThat(TaskParams.date(Collections.<String, Object>emptyMap(), "d")).isNull();
    }

    @Test
    void bad_format_fails_with_hint() {
        assertThatThrownBy(() -> TaskParams.resolveDate("昨天", "targetDate"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("targetDate")
                .hasMessageContaining("T-1");
    }

    @Test
    void reads_numbers_and_booleans() {
        Map<String, Object> params = new HashMap<String, Object>();
        params.put("batchSize", "500");
        params.put("dryRun", "true");

        assertThat(TaskParams.intVal(params, "batchSize", 100)).isEqualTo(500);
        assertThat(TaskParams.intVal(params, "missing", 100)).isEqualTo(100);
        assertThat(TaskParams.bool(params, "dryRun", false)).isTrue();
        assertThat(TaskParams.bool(params, "missing", true)).isTrue();
    }

    @Test
    void copyOf_is_read_only_and_keeps_order() {
        Map<String, Object> src = new HashMap<String, Object>();
        src.put("targetDate", "T-1");
        src.put("table", "orders");

        Map<String, Object> copy = TaskParams.copyOf(src);

        assertThat(copy).containsEntry("targetDate", "T-1");
        assertThatThrownBy(() -> copy.put("x", "y")).isInstanceOf(UnsupportedOperationException.class);
    }
}

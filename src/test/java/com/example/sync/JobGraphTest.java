package com.example.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.example.sync.job.JobGraph;
import com.example.sync.job.TableSyncJob;

class JobGraphTest {

    private static TableSyncJob job(final String id, final String source, final String... deps) {
        return new TableSyncJob() {
            @Override
            public String taskId() {
                return "t";
            }

            @Override
            public String targetName() {
                return "tgt";
            }

            @Override
            public String id() {
                return id;
            }

            @Override
            public String jobName() {
                return id;
            }

            @Override
            public String sourceName() {
                return source;
            }

            @Override
            public List<String> dependsOn() {
                return Arrays.asList(deps);
            }

            @Override
            public long sync(java.util.Map<String, Object> params, long deadlineMillis) {
                return 0;
            }
        };
    }

    private static List<String> ids(List<TableSyncJob> jobs) {
        List<String> list = new ArrayList<String>();
        for (TableSyncJob j : jobs) {
            list.add(j.id());
        }
        return list;
    }

    @Test
    void orders_parent_before_child() {
        // 故意把子表放在前面，排序后父表必须先出现
        List<TableSyncJob> sorted = JobGraph.sort(Arrays.asList(
                job("items", "s", "orders"),
                job("orders", "s")));

        assertThat(ids(sorted)).containsExactly("orders", "items");
    }

    @Test
    void three_level_chain() {
        List<TableSyncJob> sorted = JobGraph.sort(Arrays.asList(
                job("detail", "s", "items"),
                job("items", "s", "orders"),
                job("orders", "s")));

        assertThat(ids(sorted)).containsExactly("orders", "items", "detail");
    }

    @Test
    void independent_jobs_keep_input_order() {
        List<TableSyncJob> sorted = JobGraph.sort(Arrays.asList(
                job("a", "s"),
                job("b", "s"),
                job("c", "s")));

        assertThat(ids(sorted)).containsExactly("a", "b", "c");
    }

    @Test
    void cycle_is_rejected() {
        assertThatThrownBy(() -> JobGraph.sort(Arrays.asList(
                job("a", "s", "b"),
                job("b", "s", "a"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("循环");
    }

    @Test
    void missing_dependency_is_rejected() {
        assertThatThrownBy(() -> JobGraph.sort(Arrays.asList(job("a", "s", "nope"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不存在");
    }

    @Test
    void cross_source_dependency_is_rejected() {
        assertThatThrownBy(() -> JobGraph.sort(Arrays.asList(
                job("a", "src1"),
                job("b", "src2", "a"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("跨源");
    }

    @Test
    void duplicate_id_is_rejected() {
        assertThatThrownBy(() -> JobGraph.sort(Arrays.asList(
                job("a", "s"),
                job("a", "s"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("重复");
    }
}

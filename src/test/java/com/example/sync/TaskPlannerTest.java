package com.example.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.example.sync.config.SyncProperties;
import com.example.sync.core.TaskPlan;
import com.example.sync.core.TaskPlanner;
import com.example.sync.job.TableSyncJob;

class TaskPlannerTest {

    private static TableSyncJob job(final String taskId, final String id, final String source,
                                    final String target, final String... deps) {
        return new TableSyncJob() {
            @Override
            public String taskId() {
                return taskId;
            }

            @Override
            public String id() {
                return id;
            }

            @Override
            public String jobName() {
                return source + "." + id + " -> " + target + "." + id;
            }

            @Override
            public String sourceName() {
                return source;
            }

            @Override
            public String targetName() {
                return target;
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

    private static SyncProperties props() {
        SyncProperties p = new SyncProperties();
        p.getSources().put("s1", new SyncProperties.Source());
        p.getSources().put("s2", new SyncProperties.Source());
        p.getTargets().put("t1", new SyncProperties.Target());

        SyncProperties.Task a = new SyncProperties.Task();
        a.setName("任务A");
        a.setCron("0 0 2 * * ?");
        p.getTasks().put("taskA", a);

        SyncProperties.Task b = new SyncProperties.Task();
        b.setName("任务B");
        p.getTasks().put("taskB", b);
        return p;
    }

    @Test
    void two_tasks_are_grouped_and_ordered_independently() {
        // 故意交错传入，验证按任务分组
        List<TableSyncJob> jobs = Arrays.asList(
                job("taskA", "items", "s1", "t1", "orders"),
                job("taskB", "members", "s2", "t1"),
                job("taskA", "orders", "s1", "t1"));

        List<TaskPlan> plans = TaskPlanner.build(props(), jobs);

        assertThat(plans).hasSize(2);
        TaskPlan a = plans.get(0);
        assertThat(a.getId()).isEqualTo("taskA");
        assertThat(a.getSourceName()).isEqualTo("s1");
        assertThat(a.getTargetName()).isEqualTo("t1");
        assertThat(a.getCron()).isEqualTo("0 0 2 * * ?");
        assertThat(a.getChain()).extracting(TableSyncJob::id).containsExactly("orders", "items");

        TaskPlan b = plans.get(1);
        assertThat(b.getId()).isEqualTo("taskB");
        assertThat(b.getSourceName()).isEqualTo("s2");
        // 没配 cron 用全局默认
        assertThat(b.getCron()).isEqualTo("0 15 2 * * ?");
        assertThat(b.getChain()).extracting(TableSyncJob::id).containsExactly("members");
    }

    @Test
    void mixing_sources_inside_one_task_is_rejected() {
        List<TableSyncJob> jobs = Arrays.asList(
                job("taskA", "orders", "s1", "t1"),
                job("taskA", "items", "s2", "t1"));

        assertThatThrownBy(() -> TaskPlanner.build(props(), jobs))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不同源");
    }

    @Test
    void unknown_task_is_rejected() {
        List<TableSyncJob> jobs = Arrays.asList(job("taskC", "x", "s1", "t1"));

        assertThatThrownBy(() -> TaskPlanner.build(props(), jobs))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未定义的任务");
    }

    @Test
    void declared_task_without_jobs_is_rejected() {
        List<TableSyncJob> jobs = Arrays.asList(job("taskA", "orders", "s1", "t1"));

        // taskB 在配置里声明了但没有任何表
        assertThatThrownBy(() -> TaskPlanner.build(props(), jobs))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("没有任何表");
    }

    @Test
    void unknown_source_is_rejected() {
        List<TableSyncJob> jobs = Arrays.asList(
                job("taskA", "orders", "s1", "t1"),
                job("taskB", "members", "nope", "t1"));

        assertThatThrownBy(() -> TaskPlanner.build(props(), jobs))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("源不存在");
    }
}

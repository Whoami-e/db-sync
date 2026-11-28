package com.example.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import com.example.sync.config.SyncProperties;
import com.example.sync.core.TaskParams;
import com.example.sync.core.TaskTimeoutException;
import com.example.sync.job.AbstractKeysetSyncJob;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

class AbstractKeysetSyncJobTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 20);
    private static final Map<String, Object> PARAMS =
            Collections.<String, Object>singletonMap(TaskParams.TARGET_DATE, DAY.toString());

    private static final class FakeJob extends AbstractKeysetSyncJob<Integer> {

        private final List<List<Integer>> pages;
        final List<Integer> written = new ArrayList<Integer>();
        final List<Integer> batchSizes = new ArrayList<Integer>();
        final List<Object[]> cursors = new ArrayList<Object[]>();
        private int index;

        FakeJob(SyncProperties props, List<List<Integer>> pages) {
            super(props);
            this.pages = pages;
        }

        @Override
        public String taskId() {
            return "t";
        }

        @Override
        public String id() {
            return "fake";
        }

        @Override
        public String jobName() {
            return "fake";
        }

        @Override
        public String sourceName() {
            return "s";
        }

        @Override
        public String targetName() {
            return "tgt";
        }

        @Override
        protected List<Integer> fetchPage(Map<String, Object> params, Object[] cursor, int limit) {
            cursors.add(cursor);
            if (index >= pages.size()) {
                return Collections.emptyList();
            }
            return pages.get(index++);
        }

        @Override
        protected void writeBatch(List<Integer> chunk) {
            batchSizes.add(chunk.size());
            written.addAll(chunk);
        }

        @Override
        protected Object[] cursorOf(Integer lastRow) {
            return new Object[] { Long.valueOf(lastRow.longValue()) };
        }
    }

    @Test
    void pages_until_short_page_and_advances_cursor() {
        SyncProperties props = new SyncProperties();
        props.setReadPageSize(2);
        props.setWriteBatchSize(500);

        FakeJob job = new FakeJob(props, Arrays.asList(
                Arrays.asList(1, 2),
                Arrays.asList(3, 4),
                Collections.singletonList(5)));

        long total = job.sync(PARAMS, Long.MAX_VALUE);

        assertThat(total).isEqualTo(5);
        assertThat(job.written).containsExactly(1, 2, 3, 4, 5);
        assertThat(job.batchSizes).containsExactly(2, 2, 1);
        assertThat(job.cursors.get(0)).isNull();
        assertThat(job.cursors.get(1)).isEqualTo(new Object[] { 2L });
        assertThat(job.cursors.get(2)).isEqualTo(new Object[] { 4L });
    }

    @Test
    void write_batch_splits_one_page_into_multiple_batches() {
        SyncProperties props = new SyncProperties();
        props.setReadPageSize(4);
        props.setWriteBatchSize(2);

        FakeJob job = new FakeJob(props, Arrays.asList(Arrays.asList(1, 2, 3, 4)));
        long total = job.sync(PARAMS, Long.MAX_VALUE);

        assertThat(total).isEqualTo(4);
        assertThat(job.written).containsExactly(1, 2, 3, 4);
        assertThat(job.batchSizes).containsExactly(2, 2);
    }

    @Test
    void stops_when_first_page_is_empty() {
        SyncProperties props = new SyncProperties();
        props.setReadPageSize(10);

        FakeJob job = new FakeJob(props, Collections.<List<Integer>>emptyList());
        long total = job.sync(PARAMS, Long.MAX_VALUE);

        assertThat(total).isZero();
        assertThat(job.written).isEmpty();
    }

    @Test
    void deadline_in_the_past_aborts_before_first_page() {
        SyncProperties props = new SyncProperties();
        props.setReadPageSize(2);

        FakeJob job = new FakeJob(props, Arrays.asList(Arrays.asList(1, 2)));

        assertThatThrownBy(() -> job.sync(PARAMS, System.currentTimeMillis() - 1))
                .isInstanceOf(TaskTimeoutException.class)
                .hasMessageContaining("超时");
        assertThat(job.written).isEmpty();
    }

    /** 模拟真实 Job：在 fetchPage 里要求 params.targetDate */
    private static final class DateRequiringJob extends AbstractKeysetSyncJob<Integer> {

        DateRequiringJob(SyncProperties props) {
            super(props);
        }

        @Override
        public String taskId() {
            return "t";
        }

        @Override
        public String id() {
            return "date-required";
        }

        @Override
        public String jobName() {
            return "date-required";
        }

        @Override
        public String sourceName() {
            return "s";
        }

        @Override
        public String targetName() {
            return "tgt";
        }

        @Override
        protected List<Integer> fetchPage(Map<String, Object> params, Object[] cursor, int limit) {
            requireTargetDate(params);
            return Collections.emptyList();
        }

        @Override
        protected void writeBatch(List<Integer> chunk) {
        }

        @Override
        protected Object[] cursorOf(Integer lastRow) {
            return new Object[] { lastRow };
        }
    }

    @Test
    void missing_target_date_fails_with_clear_message() {
        SyncProperties props = new SyncProperties();
        DateRequiringJob job = new DateRequiringJob(props);

        assertThatThrownBy(() -> job.sync(Collections.<String, Object>emptyMap(), Long.MAX_VALUE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("targetDate");
    }

    @Test
    void dry_run_does_not_write() {
        SyncProperties props = new SyncProperties();
        props.setReadPageSize(2);
        props.setDryRun(true);

        FakeJob job = new FakeJob(props, Arrays.asList(
                Arrays.asList(1, 2),
                Collections.singletonList(3)));

        long total = job.sync(PARAMS, Long.MAX_VALUE);

        assertThat(total).isEqualTo(3);
        assertThat(job.written).isEmpty();
    }

    /** 用假时钟模拟"每页耗时 stepMs"，测试无需真的 sleep */
    private static final class ClockJob extends AbstractKeysetSyncJob<Integer> {

        private final List<List<Integer>> pages;
        private final long stepMs;
        private long clock = 1_000_000L;
        private int index;

        ClockJob(SyncProperties props, List<List<Integer>> pages, long stepMs) {
            super(props);
            this.pages = pages;
            this.stepMs = stepMs;
        }

        @Override
        protected long now() {
            return clock;
        }

        @Override
        public String taskId() {
            return "t";
        }

        @Override
        public String id() {
            return "clock";
        }

        @Override
        public String jobName() {
            return "clock";
        }

        @Override
        public String sourceName() {
            return "s";
        }

        @Override
        public String targetName() {
            return "tgt";
        }

        @Override
        protected List<Integer> fetchPage(Map<String, Object> params, Object[] cursor, int limit) {
            clock += stepMs;
            if (index >= pages.size()) {
                return Collections.emptyList();
            }
            return pages.get(index++);
        }

        @Override
        protected void writeBatch(List<Integer> chunk) {
        }

        @Override
        protected Object[] cursorOf(Integer lastRow) {
            return new Object[] { Long.valueOf(lastRow.longValue()) };
        }
    }

    @Test
    void logs_progress_at_info_interval() {
        SyncProperties props = new SyncProperties();
        props.setReadPageSize(1);
        props.setWriteBatchSize(1);
        props.setProgressLogIntervalSeconds(1);

        ClockJob job = new ClockJob(props, Arrays.asList(
                Collections.singletonList(1),
                Collections.singletonList(2)), 600L);

        final long[] total = new long[1];
        List<String> logs = captureInfoLogs(() -> total[0] = job.sync(PARAMS, Long.MAX_VALUE));

        assertThat(total[0]).isEqualTo(2L);
        assertThat(logs).anyMatch(m -> m.contains("开始同步"));
        assertThat(logs).anyMatch(m -> m.contains("进行中") && m.contains("2 行") && m.contains("2 页"));
    }

    @Test
    void progress_logging_is_off_when_interval_is_zero() {
        SyncProperties props = new SyncProperties();
        props.setReadPageSize(1);
        props.setWriteBatchSize(1);
        props.setProgressLogIntervalSeconds(0);

        ClockJob job = new ClockJob(props, Arrays.asList(
                Collections.singletonList(1),
                Collections.singletonList(2)), 600L);

        List<String> logs = captureInfoLogs(() -> job.sync(PARAMS, Long.MAX_VALUE));

        assertThat(logs).anyMatch(m -> m.contains("进度日志已关闭"));
        assertThat(logs).noneMatch(m -> m.contains("进行中"));
    }

    private static List<String> captureInfoLogs(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(AbstractKeysetSyncJob.class);
        Level previous = logger.getLevel();
        ListAppender<ILoggingEvent> appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.setLevel(Level.INFO);
        logger.addAppender(appender);
        try {
            action.run();
            return appender.list.stream()
                    .map(ILoggingEvent::getFormattedMessage)
                    .collect(Collectors.toList());
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(previous);
        }
    }
}

package com.example.sync.config;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 配置分层：
 *   sources  连接池（可多个源）
 *   targets  连接池（可多个目标）
 *   tasks    调度单元：一个任务 = 一组表 + 自己的 cron
 * 表链和 SQL 在代码里，任务只描述"什么时候跑、跑哪一组表"。
 */
@ConfigurationProperties(prefix = "sync")
public class SyncProperties {

    private String defaultCron = "0 15 2 * * ?";
    private String cronStore = "./conf";
    private Druid druid = new Druid();
    /** 每次从源库读多少行（P1：与写批大小解耦，读页调大能显著提升读吞吐） */
    private int readPageSize = 2000;
    /** 每批提交多少行（受 Oracle 绑定变量上限约束：列数 × 该值 < 65535） */
    private int writeBatchSize = 1000;
    /** 同步过程中每隔多少秒打一条进度日志（INFO 级，含行数/页数/耗时/游标）；0 表示关闭 */
    private int progressLogIntervalSeconds = 30;
    /** 单个任务超时（分钟），0 表示不限；到点后停止后续表并释放锁 */
    private int taskTimeoutMinutes = 120;
    /** 执行记录目录 */
    private String runLogDir = "./conf/runs";
    /** 执行记录保留天数 */
    private int runLogRetentionDays = 30;
    /** 失败自动重试次数（含首次） */
    private int retryMaxAttempts = 3;
    /** 重试间隔（秒） */
    private int retryIntervalSeconds = 300;
    /** /ops/health 判定"太久没成功"的小时数 */
    private int healthMaxStaleHours = 26;
    /** 只读不写，用于联调 */
    private boolean dryRun;
    /** 本地演示：启动时在 H2 里建表并灌入样例数据（真实环境必须 false） */
    private boolean demoInit;
    /** 源库连接配置，key 被 Job 的 sourceName() 引用 */
    private Map<String, Source> sources = new LinkedHashMap<String, Source>();
    /** 目标库连接配置，key 被 Job 的 targetName() 引用 */
    private Map<String, Target> targets = new LinkedHashMap<String, Target>();
    /** 调度单元：key 被 Job 的 taskId() 引用 */
    private Map<String, Task> tasks = new LinkedHashMap<String, Task>();

    public String cronOf(Task task) {
        if (task != null && task.getCron() != null && !task.getCron().trim().isEmpty()) {
            return task.getCron();
        }
        return defaultCron;
    }

    public String getDefaultCron() {
        return defaultCron;
    }

    public void setDefaultCron(String defaultCron) {
        this.defaultCron = defaultCron;
    }

    public String getCronStore() {
        return cronStore;
    }

    public void setCronStore(String cronStore) {
        this.cronStore = cronStore;
    }

    public Druid getDruid() {
        return druid;
    }

    public void setDruid(Druid druid) {
        this.druid = druid;
    }

    public int getReadPageSize() {
        return readPageSize;
    }

    public void setReadPageSize(int readPageSize) {
        this.readPageSize = readPageSize;
    }

    public int getWriteBatchSize() {
        return writeBatchSize;
    }

    public void setWriteBatchSize(int writeBatchSize) {
        this.writeBatchSize = writeBatchSize;
    }

    public int getProgressLogIntervalSeconds() {
        return progressLogIntervalSeconds;
    }

    public void setProgressLogIntervalSeconds(int progressLogIntervalSeconds) {
        this.progressLogIntervalSeconds = progressLogIntervalSeconds;
    }

    public boolean isDryRun() {
        return dryRun;
    }

    public void setDryRun(boolean dryRun) {
        this.dryRun = dryRun;
    }

    public int getTaskTimeoutMinutes() {
        return taskTimeoutMinutes;
    }

    public void setTaskTimeoutMinutes(int taskTimeoutMinutes) {
        this.taskTimeoutMinutes = taskTimeoutMinutes;
    }

    public String getRunLogDir() {
        return runLogDir;
    }

    public void setRunLogDir(String runLogDir) {
        this.runLogDir = runLogDir;
    }

    public int getRunLogRetentionDays() {
        return runLogRetentionDays;
    }

    public void setRunLogRetentionDays(int runLogRetentionDays) {
        this.runLogRetentionDays = runLogRetentionDays;
    }

    public int getRetryMaxAttempts() {
        return retryMaxAttempts;
    }

    public void setRetryMaxAttempts(int retryMaxAttempts) {
        this.retryMaxAttempts = retryMaxAttempts;
    }

    public int getRetryIntervalSeconds() {
        return retryIntervalSeconds;
    }

    public void setRetryIntervalSeconds(int retryIntervalSeconds) {
        this.retryIntervalSeconds = retryIntervalSeconds;
    }

    public int getHealthMaxStaleHours() {
        return healthMaxStaleHours;
    }

    public void setHealthMaxStaleHours(int healthMaxStaleHours) {
        this.healthMaxStaleHours = healthMaxStaleHours;
    }

    public boolean isDemoInit() {
        return demoInit;
    }

    public void setDemoInit(boolean demoInit) {
        this.demoInit = demoInit;
    }

    public Map<String, Source> getSources() {
        return sources;
    }

    public void setSources(Map<String, Source> sources) {
        this.sources = sources;
    }

    public Map<String, Target> getTargets() {
        return targets;
    }

    public void setTargets(Map<String, Target> targets) {
        this.targets = targets;
    }

    public Map<String, Task> getTasks() {
        return tasks;
    }

    public void setTasks(Map<String, Task> tasks) {
        this.tasks = tasks;
    }

    public static class Task {

        private String name;
        private String cron;
        private boolean enabled = true;
        /**
         * 任务参数：完全自由，由具体 Job 解释。
         * 常见用法：targetDate=T-1（昨天）、targetDate=2026-11-20、batchSize=500、表名等。
         * 框架不解释这些键，只负责原样传给 Job，并支持 /ops/run 临时覆盖。
         */
        private Map<String, Object> params = new LinkedHashMap<String, Object>();

        public String getName() {
            return name;
        }

        public void setName(String name) {
            this.name = name;
        }

        public String getCron() {
            return cron;
        }

        public void setCron(String cron) {
            this.cron = cron;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public Map<String, Object> getParams() {
            return params;
        }

        public void setParams(Map<String, Object> params) {
            this.params = params;
        }
    }

    /** Druid 公共参数 */
    public static class Druid {

        private int initialSize = 0;
        private int minIdle = 1;
        private int maxActivePerSource = 8;
        private int maxActivePerTarget = 12;
        private long maxWait = 15000L;
        private long timeBetweenEvictionRunsMillis = 60000L;
        private long minEvictableIdleTimeMillis = 300000L;
        private boolean statViewServlet;
        private String statViewAllow = "127.0.0.1";
        private String statViewUsername = "druid";
        private String statViewPassword = "";

        public int getInitialSize() {
            return initialSize;
        }

        public void setInitialSize(int initialSize) {
            this.initialSize = initialSize;
        }

        public int getMinIdle() {
            return minIdle;
        }

        public void setMinIdle(int minIdle) {
            this.minIdle = minIdle;
        }

        public int getMaxActivePerSource() {
            return maxActivePerSource;
        }

        public void setMaxActivePerSource(int maxActivePerSource) {
            this.maxActivePerSource = maxActivePerSource;
        }

        public int getMaxActivePerTarget() {
            return maxActivePerTarget;
        }

        public void setMaxActivePerTarget(int maxActivePerTarget) {
            this.maxActivePerTarget = maxActivePerTarget;
        }

        public long getMaxWait() {
            return maxWait;
        }

        public void setMaxWait(long maxWait) {
            this.maxWait = maxWait;
        }

        public long getTimeBetweenEvictionRunsMillis() {
            return timeBetweenEvictionRunsMillis;
        }

        public void setTimeBetweenEvictionRunsMillis(long v) {
            this.timeBetweenEvictionRunsMillis = v;
        }

        public long getMinEvictableIdleTimeMillis() {
            return minEvictableIdleTimeMillis;
        }

        public void setMinEvictableIdleTimeMillis(long v) {
            this.minEvictableIdleTimeMillis = v;
        }

        public boolean isStatViewServlet() {
            return statViewServlet;
        }

        public void setStatViewServlet(boolean statViewServlet) {
            this.statViewServlet = statViewServlet;
        }

        public String getStatViewAllow() {
            return statViewAllow;
        }

        public void setStatViewAllow(String statViewAllow) {
            this.statViewAllow = statViewAllow;
        }

        public String getStatViewUsername() {
            return statViewUsername;
        }

        public void setStatViewUsername(String statViewUsername) {
            this.statViewUsername = statViewUsername;
        }

        public String getStatViewPassword() {
            return statViewPassword;
        }

        public void setStatViewPassword(String statViewPassword) {
            this.statViewPassword = statViewPassword;
        }
    }

    public static class Source {

        private String compat = "A";
        /** gauss | oracle：只影响心跳 SQL 与 demo 初始化，不影响同步逻辑 */
        private String dialect = "gauss";
        private String url;
        private String username;
        /** 密文或明文 */
        private String password;
        /** 该库自己的 Druid RSA 公钥；非空则 password 按密文解密，为空则按明文 */
        private String passwordPublicKey = "";
        private String driver = "org.postgresql.Driver";

        public String getCompat() {
            return compat;
        }

        public void setCompat(String compat) {
            this.compat = compat;
        }

        public String getDialect() {
            return dialect;
        }

        public void setDialect(String dialect) {
            this.dialect = dialect;
        }

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public String getPasswordPublicKey() {
            return passwordPublicKey;
        }

        public void setPasswordPublicKey(String passwordPublicKey) {
            this.passwordPublicKey = passwordPublicKey;
        }

        public String getDriver() {
            return driver;
        }

        public void setDriver(String driver) {
            this.driver = driver;
        }
    }

    public static class Target {

        /** gauss | oracle：只影响心跳 SQL 与 demo 初始化，不影响同步逻辑 */
        private String dialect = "oracle";
        private String url;
        private String username;
        /** 密文或明文 */
        private String password;
        /** 该库自己的 Druid RSA 公钥；非空则 password 按密文解密，为空则按明文 */
        private String passwordPublicKey = "";
        private String driver = "oracle.jdbc.OracleDriver";

        public String getDialect() {
            return dialect;
        }

        public void setDialect(String dialect) {
            this.dialect = dialect;
        }

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public String getPasswordPublicKey() {
            return passwordPublicKey;
        }

        public void setPasswordPublicKey(String passwordPublicKey) {
            this.passwordPublicKey = passwordPublicKey;
        }

        public String getDriver() {
            return driver;
        }

        public void setDriver(String driver) {
            this.driver = driver;
        }
    }
}

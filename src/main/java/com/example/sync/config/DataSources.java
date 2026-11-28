package com.example.sync.config;

import java.util.LinkedHashMap;
import java.util.Map;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

import com.alibaba.druid.pool.DruidDataSource;

/**
 * Druid 连接池管理器：给每个源、每个目标各建一个池。
 *
 * <p>关键约定：
 * <ul>
 *   <li><b>懒建连</b>：只设置 initialSize，不调用 {@code init()}。Druid 在第一次
 *       {@code getConnection()} 时才真正建连，所以某个库暂时不可用不会阻塞应用启动；</li>
 *   <li><b>不暴露 DataSource Bean</b>：这些池由本类持有，通过 {@link #source(String)} /
 *       {@link #target(String)} 按名字取，避免 Spring 的单数据源自动装配误判；</li>
 *   <li><b>占位符校验</b>：Spring 对解析不了的 {@code ${ENV}} 不会报错，而是保留字面量，
 *       所以这里主动检查，防止拿 {@code "${SOME_ENV}"} 这种字符串去连库。</li>
 * </ul>
 */
@Component
public class DataSources implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(DataSources.class);

    /** 源池：key = sync.sources 下的名字 */
    private final Map<String, DruidDataSource> sources = new LinkedHashMap<String, DruidDataSource>();
    /** 目标池：key = sync.targets 下的名字 */
    private final Map<String, DruidDataSource> targets = new LinkedHashMap<String, DruidDataSource>();

    public DataSources(SyncProperties props) {
        SyncProperties.Druid d = props.getDruid();

        for (Map.Entry<String, SyncProperties.Source> e : props.getSources().entrySet()) {
            final String name = e.getKey();
            SyncProperties.Source s = e.getValue();
            String url = requireResolved("sync.sources." + name + ".url", s.getUrl());
            DruidDataSource ds = build("src-" + name,
                    url,
                    requireResolved("sync.sources." + name + ".username", s.getUsername()),
                    resolvePassword("sync.sources." + name + ".password", url,
                            s.getPasswordPublicKey(), s.getPassword()),
                    requireResolved("sync.sources." + name + ".driver", s.getDriver()),
                    d.getMaxActivePerSource(), d, s.getDialect());
            sources.put(name, ds);
            log.info("Druid 源池 {} (compat={}) -> {}", name, s.getCompat(), s.getUrl());
        }

        for (Map.Entry<String, SyncProperties.Target> e : props.getTargets().entrySet()) {
            final String name = e.getKey();
            SyncProperties.Target t = e.getValue();
            String url = requireResolved("sync.targets." + name + ".url", t.getUrl());
            DruidDataSource ds = build("tgt-" + name,
                    url,
                    requireResolved("sync.targets." + name + ".username", t.getUsername()),
                    resolvePassword("sync.targets." + name + ".password", url,
                            t.getPasswordPublicKey(), t.getPassword()),
                    requireResolved("sync.targets." + name + ".driver", t.getDriver()),
                    d.getMaxActivePerTarget(), d, t.getDialect());
            targets.put(name, ds);
            log.info("Druid 目标池 {} -> {}", name, t.getUrl());
        }
    }

    /**
     * 创建一个 Druid 池。
     *
     * @param poolName 池名（会出现在 Druid 监控页和日志里）
     * @param dialect oracle 时用 {@code SELECT 1 FROM DUAL} 做心跳，其余用 {@code SELECT 1}
     */
    private DruidDataSource build(String poolName, String url, String username, String password,
                                  String driver, int maxActive, SyncProperties.Druid d, String dialect) {
        DruidDataSource ds = new DruidDataSource();
        ds.setName(poolName);
        ds.setDriverClassName(driver);
        ds.setUrl(url);
        ds.setUsername(username);
        ds.setPassword(password);

        // 池容量：单线程同步用不到很多连接，留余量给运维查询
        ds.setInitialSize(Math.max(0, d.getInitialSize()));
        ds.setMinIdle(Math.max(1, d.getMinIdle()));
        ds.setMaxActive(Math.max(1, maxActive));
        ds.setMaxWait(d.getMaxWait() > 0 ? d.getMaxWait() : 15000L);

        // 心跳：避免拿到已被防火墙/DB 断开的死连接
        ds.setValidationQuery("oracle".equalsIgnoreCase(dialect) ? "SELECT 1 FROM DUAL" : "SELECT 1");
        ds.setTestWhileIdle(true);
        ds.setTestOnBorrow(false);
        ds.setTestOnReturn(false);
        ds.setKeepAlive(true);
        ds.setTimeBetweenEvictionRunsMillis(d.getTimeBetweenEvictionRunsMillis());
        ds.setMinEvictableIdleTimeMillis(d.getMinEvictableIdleTimeMillis());

        // 只开 stat 过滤器：wall 会拦截我们手写的 MERGE / 子查询
        try {
            ds.setFilters("stat");
        } catch (java.sql.SQLException ex) {
            throw new IllegalStateException("Druid 过滤器初始化失败: " + poolName, ex);
        }

        // 取连接失败时不要无限重试（配合 maxWait 控制最长等待）
        ds.setBreakAfterAcquireFailure(false);
        return ds;
    }

    /**
     * 校验配置项确实被解析了。
     * <p>Spring Boot 的 @ConfigurationProperties 对无法解析的 ${ENV} 不会报错，
     * 而是把 "${ENV}" 原样当成字符串。这里主动拦住：
     * 宁可启动失败，也不要拿一个字面量地址去连库。
     */
    private static String requireResolved(String key, String value) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalStateException("缺少配置项 " + key + "，请检查对应的 profile 文件或环境变量");
        }
        return requireNotPlaceholder(key, value);
    }

    /**
     * 允许空值（例如 H2 的 sa 空密码、或某些库允许空密码），
     * 但仍然拒绝未解析的 ${ENV}。密码用这个。
     */
    private static String requireResolvedAllowEmpty(String key, String value) {
        if (value == null) {
            return "";
        }
        return requireNotPlaceholder(key, value);
    }

    /**
     * 解析密码：先校验占位符，再按该库自己的公钥解密。
     * <p>非 H2 库不允许空密码——生产上忘了填密码应该在启动时报错，而不是等连库时才发现。
     */
    private static String resolvePassword(String key, String url, String publicKey, String password) {
        String value = requireResolvedAllowEmpty(key, password);
        if (value.isEmpty() && !isH2(url)) {
            throw new IllegalStateException("配置项 " + key + " 为空：非 H2 数据库必须配置密码"
                    + (publicKey == null || publicKey.trim().isEmpty()
                    ? "（当前未配置 password-public-key，密码按明文处理）" : "（已配置公钥，请填密文）"));
        }
        return PasswordResolver.decryptIfNeeded(key, publicKey, value);
    }

    /** 判断是不是 H2（本地模拟用），H2 允许空密码 */
    private static boolean isH2(String url) {
        return url != null && url.startsWith("jdbc:h2:");
    }

    /** 值里残留 ${...} 说明环境变量没设置，直接失败 */
    private static String requireNotPlaceholder(String key, String value) {
        int from = value.indexOf("${");
        if (from >= 0) {
            int to = value.indexOf('}', from);
            String name = to > from ? value.substring(from + 2, to) : value;
            throw new IllegalStateException("配置项 " + key + " 未解析，当前值 [" + value
                    + "]。请设置环境变量 " + name + "，或在对应 profile 中填写真实值");
        }
        return value;
    }

    /** 按名字取源连接池 */
    public DataSource source(String name) {
        DruidDataSource ds = sources.get(name);
        if (ds == null) {
            throw new IllegalArgumentException("未配置的源: " + name + "，可选: " + sources.keySet());
        }
        return ds;
    }

    /** 按名字取目标连接池 */
    public DataSource target(String name) {
        DruidDataSource ds = targets.get(name);
        if (ds == null) {
            throw new IllegalArgumentException("未配置的目标: " + name + "，可选: " + targets.keySet());
        }
        return ds;
    }

    /** 应用关闭时释放所有池 */
    @Override
    public void destroy() {
        for (DruidDataSource ds : sources.values()) {
            ds.close();
        }
        for (DruidDataSource ds : targets.values()) {
            ds.close();
        }
    }
}

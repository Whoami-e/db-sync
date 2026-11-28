package com.example.sync.config;

import java.util.LinkedHashMap;
import java.util.Map;

import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 按"源/目标名字"索引的 MyBatis 绑定。
 *
 * <p>每个库一套（互不共享连接/事务）：
 * <ul>
 *   <li>{@code read}：SIMPLE 执行器，单条查询用，不在事务里就是自动提交；</li>
 *   <li>{@code batch}：BATCH 执行器，必须配合 {@code tx} 使用，攒够了一次性提交；</li>
 *   <li>{@code tx}：该库的 {@link TransactionTemplate}，包住一批写入。</li>
 * </ul>
 *
 * <p>Job 通过 {@link #source(String)} / {@link #target(String)} 拿到自己的那套，
 * 不直接接触 SqlSessionFactory 或 DataSource。
 */
public class SqlTemplates {

    private final Map<String, Db> sources = new LinkedHashMap<String, Db>();
    private final Map<String, Db> targets = new LinkedHashMap<String, Db>();

    public SqlTemplates(Map<String, Db> sources, Map<String, Db> targets) {
        this.sources.putAll(sources);
        this.targets.putAll(targets);
    }

    public Db source(String name) {
        Db db = sources.get(name);
        if (db == null) {
            throw new IllegalArgumentException("未配置的源: " + name + "，可选: " + sources.keySet());
        }
        return db;
    }

    public Db target(String name) {
        Db db = targets.get(name);
        if (db == null) {
            throw new IllegalArgumentException("未配置的目标: " + name + "，可选: " + targets.keySet());
        }
        return db;
    }

    /** 一个数据源的 MyBatis/事务绑定 */
    public static final class Db {

        private final SqlSessionTemplate read;
        private final SqlSessionTemplate batch;
        private final TransactionTemplate tx;

        public Db(SqlSessionTemplate read, SqlSessionTemplate batch, TransactionTemplate tx) {
            this.read = read;
            this.batch = batch;
            this.tx = tx;
        }

        /** 查询用（SIMPLE，不在事务里即自动提交） */
        public SqlSessionTemplate getRead() {
            return read;
        }

        /** 批量写入用（BATCH，必须包在 {@link #getTx()} 里） */
        public SqlSessionTemplate getBatch() {
            return batch;
        }

        /** 该库的事务模板 */
        public TransactionTemplate getTx() {
            return tx;
        }
    }
}

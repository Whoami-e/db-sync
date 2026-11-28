package com.example.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;

import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ExecutorType;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.type.JdbcType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.alibaba.druid.pool.DruidDataSource;
import com.example.sync.config.SqlTemplates;
import com.example.sync.core.Mybatis;
import com.example.sync.mapper.OrderTargetMapper;
import com.example.sync.model.Order;

/**
 * 验证 mybatis-spring 的写路径：BATCH 攒批 + TransactionTemplate 提交/回滚。
 * 用 H2 的 Oracle 模式模拟目标库。
 */
class MybatisWriteTransactionTest {

    private static DruidDataSource ds;
    private static SqlTemplates.Db db;

    @BeforeAll
    static void setUp() throws Exception {
        ds = new DruidDataSource();
        ds.setDriverClassName("org.h2.Driver");
        ds.setUrl("jdbc:h2:mem:targettx;MODE=Oracle;DB_CLOSE_DELAY=-1");
        ds.setUsername("sa");
        ds.setPassword("");
        ds.setInitialSize(0);
        ds.setValidationQuery("SELECT 1");

        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE SCHEMA IF NOT EXISTS ORDER_SYNC");
            s.execute("CREATE TABLE IF NOT EXISTS ORDER_SYNC.ORDERS ("
                    + " ORDER_ID VARCHAR2(40) PRIMARY KEY,"
                    + " ORDER_NO VARCHAR2(64),"
                    + " AMOUNT NUMBER(10,2),"
                    + " ORDER_DATE DATE)");
        }

        Configuration cfg = new Configuration();
        cfg.setJdbcTypeForNull(JdbcType.NULL);
        cfg.setMapUnderscoreToCamelCase(true);
        cfg.addMapper(OrderTargetMapper.class);

        SqlSessionFactoryBean bean = new SqlSessionFactoryBean();
        bean.setDataSource(ds);
        bean.setConfiguration(cfg);
        SqlSessionFactory factory = bean.getObject();

        SqlSessionTemplate read = new SqlSessionTemplate(factory);
        SqlSessionTemplate batch = new SqlSessionTemplate(factory, ExecutorType.BATCH);
        db = new SqlTemplates.Db(read, batch,
                new TransactionTemplate(new DataSourceTransactionManager(ds)));
    }

    @AfterEach
    void clearTable() throws Exception {
        execute("DELETE FROM ORDER_SYNC.ORDERS");
    }

    @AfterAll
    static void tearDown() {
        if (ds != null) {
            ds.close();
        }
    }

    @Test
    void batch_write_commits_on_success() throws Exception {
        Mybatis.write(db, session -> {
            OrderTargetMapper mapper = session.getMapper(OrderTargetMapper.class);
            mapper.mergeOne(order("00000000-0000-4000-8000-000000000001"));
            mapper.mergeOne(order("00000000-0000-4000-8000-000000000002"));
            mapper.mergeOne(order("00000000-0000-4000-8000-000000000003"));
        });

        assertThat(count()).isEqualTo(3);
    }

    @Test
    void exception_rolls_back_whole_batch() throws Exception {
        assertThatThrownBy(() -> Mybatis.write(db, session -> {
            OrderTargetMapper mapper = session.getMapper(OrderTargetMapper.class);
            mapper.mergeOne(order("00000000-0000-4000-8000-000000000001"));
            mapper.mergeOne(order("00000000-0000-4000-8000-000000000002"));
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(count()).isZero();
    }

    @Test
    void merge_is_idempotent() throws Exception {
        Mybatis.write(db, session -> session.getMapper(OrderTargetMapper.class).mergeOne(order("00000000-0000-4000-8000-000000000001")));
        Mybatis.write(db, session -> session.getMapper(OrderTargetMapper.class).mergeOne(order("00000000-0000-4000-8000-000000000001")));

        assertThat(count()).isEqualTo(1);
    }

    private static Order order(String id) {
        Order o = new Order();
        o.setOrderId(id);
        o.setOrderNo("NO-" + id);
        o.setAmount(new BigDecimal("10.50"));
        o.setOrderDate(LocalDate.of(2026, 11, 20));
        return o;
    }

    private static void execute(String sql) throws Exception {
        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    private static long count() throws Exception {
        try (Connection c = ds.getConnection();
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM ORDER_SYNC.ORDERS")) {
            rs.next();
            return rs.getLong(1);
        }
    }
}

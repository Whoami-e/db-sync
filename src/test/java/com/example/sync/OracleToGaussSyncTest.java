package com.example.sync;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.ExecutorType;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.type.JdbcType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.alibaba.druid.pool.DruidDataSource;
import com.example.sync.config.SqlTemplates;
import com.example.sync.config.SyncProperties;
import com.example.sync.job.OracleToGaussOrdersJob;
import com.example.sync.mapper.GaussOrderTargetMapper;
import com.example.sync.mapper.OracleOrderSourceMapper;

/**
 * 演示并验证 Oracle -> 高斯 的完整链路：
 * 源端 FETCH FIRST 翻页，目标端 UPDATE + INSERT ... NOT EXISTS，无 MERGE。
 */
class OracleToGaussSyncTest {

    private static final String ID1 = "00000000-0000-4000-8000-000000000001";
    private static final String ID2 = "00000000-0000-4000-8000-000000000002";
    private static final String ID3 = "00000000-0000-4000-8000-000000000003";
    private static final String OLD = "00000000-0000-4000-8000-000000000009";
    private static final String STALE = "00000000-0000-4000-8000-0000000000aa";

    private static final LocalDate DAY = LocalDate.now().minusDays(1);

    private static DruidDataSource sourceDs;
    private static DruidDataSource targetDs;
    private static OracleToGaussOrdersJob job;

    @BeforeAll
    static void setUp() throws Exception {
        sourceDs = h2("jdbc:h2:mem:ora_src_test;MODE=Oracle;DB_CLOSE_DELAY=-1");
        try (Connection c = sourceDs.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE SCHEMA IF NOT EXISTS ORD_SRC");
            s.execute("CREATE TABLE ORD_SRC.ORDERS ("
                    + " ORDER_ID VARCHAR2(40) PRIMARY KEY, ORDER_NO VARCHAR2(64),"
                    + " AMOUNT NUMBER(10,2), ORDER_DATE DATE)");
            insertOracle(c, ID1, "ORA-001", DAY);
            insertOracle(c, ID2, "ORA-002", DAY);
            insertOracle(c, ID3, "ORA-003", DAY);
            insertOracle(c, OLD, "ORA-OLD", DAY.minusDays(4));
        }

        targetDs = h2("jdbc:h2:mem:gauss_tgt_test;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        try (Connection c = targetDs.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE public.orders ("
                    + " order_id VARCHAR(40) PRIMARY KEY, order_no VARCHAR(64),"
                    + " amount NUMERIC(10,2), order_date DATE)");
            // 预置一条"旧值"：验证 UPDATE 分支
            s.execute("INSERT INTO public.orders VALUES ('" + ID1 + "', 'STALE', 1.00, DATE '2020-01-01')");
            // 预置一条无关数据：验证不会被误删
            s.execute("INSERT INTO public.orders VALUES ('" + STALE + "', 'KEEP', 9.99, DATE '2020-01-01')");
        }

        SqlTemplates templates = new SqlTemplates(
                Collections.singletonMap("oracle", db(sourceDs, OracleOrderSourceMapper.class)),
                Collections.singletonMap("gauss", db(targetDs, GaussOrderTargetMapper.class)));

        SyncProperties props = new SyncProperties();
        props.setReadPageSize(2);   // 3 行 → 两页，覆盖游标翻页
        props.setWriteBatchSize(10);

        job = new OracleToGaussOrdersJob(templates, props);
    }

    @AfterAll
    static void tearDown() {
        if (sourceDs != null) {
            sourceDs.close();
        }
        if (targetDs != null) {
            targetDs.close();
        }
    }

    @Test
    void syncs_only_target_date_then_is_idempotent() throws Exception {
        Map<String, Object> params = Collections.<String, Object>singletonMap("targetDate", DAY.toString());

        long rows = job.sync(params, Long.MAX_VALUE);
        assertThat(rows).isEqualTo(3);

        // 目标：3 条同步 + 1 条无关 = 4
        assertThat(count()).isEqualTo(4);
        // UPDATE 分支生效：旧值被覆盖
        assertThat(orderNo(ID1)).isEqualTo("ORA-001");
        // INSERT 分支生效
        assertThat(orderNo(ID2)).isEqualTo("ORA-002");
        assertThat(orderNo(ID3)).isEqualTo("ORA-003");
        // 非目标日期的行没被同步
        assertThat(orderNo(OLD)).isNull();
        // 无关数据没被动
        assertThat(orderNo(STALE)).isEqualTo("KEEP");

        // 再跑一次：行数不变（幂等）
        long again = job.sync(params, Long.MAX_VALUE);
        assertThat(again).isEqualTo(3);
        assertThat(count()).isEqualTo(4);
    }

    private static DruidDataSource h2(String url) {
        DruidDataSource ds = new DruidDataSource();
        ds.setDriverClassName("org.h2.Driver");
        ds.setUrl(url);
        ds.setUsername("sa");
        ds.setPassword("");
        ds.setInitialSize(0);
        ds.setValidationQuery("SELECT 1");
        return ds;
    }

    private static SqlTemplates.Db db(DruidDataSource ds, Class<?> mapper) throws Exception {
        Configuration cfg = new Configuration();
        cfg.setMapUnderscoreToCamelCase(true);
        cfg.setJdbcTypeForNull(JdbcType.NULL);
        cfg.addMapper(mapper);

        SqlSessionFactoryBean bean = new SqlSessionFactoryBean();
        bean.setDataSource(ds);
        bean.setConfiguration(cfg);
        SqlSessionFactory factory = bean.getObject();

        SqlSessionTemplate read = new SqlSessionTemplate(factory);
        SqlSessionTemplate batch = new SqlSessionTemplate(factory, ExecutorType.BATCH);
        return new SqlTemplates.Db(read, batch,
                new TransactionTemplate(new DataSourceTransactionManager(ds)));
    }

    private static void insertOracle(Connection c, String id, String no, LocalDate day) throws Exception {
        try (java.sql.PreparedStatement ps = c.prepareStatement(
                "INSERT INTO ORD_SRC.ORDERS (ORDER_ID, ORDER_NO, AMOUNT, ORDER_DATE) VALUES (?,?,?,?)")) {
            ps.setString(1, id);
            ps.setString(2, no);
            ps.setBigDecimal(3, new BigDecimal("10.50"));
            ps.setDate(4, java.sql.Date.valueOf(day));
            ps.executeUpdate();
        }
    }

    private static long count() throws Exception {
        try (Connection c = targetDs.getConnection();
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM public.orders")) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static String orderNo(String id) throws Exception {
        try (Connection c = targetDs.getConnection();
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT order_no FROM public.orders WHERE order_id = '" + id + "'")) {
            return rs.next() ? rs.getString(1) : null;
        }
    }
}

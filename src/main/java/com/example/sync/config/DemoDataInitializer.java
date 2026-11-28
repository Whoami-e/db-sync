package com.example.sync.config;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 本地演示用的初始化器。
 *
 * 因为你本地没有高斯和 Oracle，这里用两个 H2 内存库分别模拟：
 *   - 源库：H2 MODE=PostgreSQL  → 模拟【高斯数据库】
 *   - 目标库：H2 MODE=Oracle    → 模拟【Oracle】
 *
 * 只有 sync.demo-init=true 且数据源确实是 H2 时才会执行；
 * 连真实库时必须改成 false，否则它不会动你的数据（有 H2 判断兜底）。
 */
@Component
public class DemoDataInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataInitializer.class);

    private final SyncProperties props;
    private final DataSources dataSources;

    public DemoDataInitializer(SyncProperties props, DataSources dataSources) {
        this.props = props;
        this.dataSources = dataSources;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!props.isDemoInit()) {
            return;
        }
        int done = 0;
        for (Map.Entry<String, SyncProperties.Source> e : props.getSources().entrySet()) {
            if (!isH2(e.getValue().getUrl())) {
                log.warn("demo-init: 源 {} 不是 H2，跳过初始化", e.getKey());
                continue;
            }
            try (Connection c = dataSources.source(e.getKey()).getConnection()) {
                if ("oracle".equalsIgnoreCase(e.getValue().getDialect())) {
                    initOracleSourceTables(c);
                    seedOracleSourceData(c);
                    log.info("【模拟 Oracle】源 {} 已就绪：ORD_SRC.ORDERS", e.getKey());
                } else {
                    initSourceTables(c);
                    seedSourceData(c);
                    log.info("【模拟高斯数据库】源 {} 已就绪：public.orders / public.order_item / public.member", e.getKey());
                }
                done++;
            } catch (SQLException ex) {
                throw new IllegalStateException("初始化模拟高斯库失败: " + e.getKey(), ex);
            }
        }
        for (Map.Entry<String, SyncProperties.Target> e : props.getTargets().entrySet()) {
            if (!isH2(e.getValue().getUrl())) {
                log.warn("demo-init: 目标 {} 不是 H2，跳过初始化", e.getKey());
                continue;
            }
            try (Connection c = dataSources.target(e.getKey()).getConnection()) {
                if ("gauss".equalsIgnoreCase(e.getValue().getDialect())) {
                    initGaussTargetTables(c);
                    log.info("【模拟高斯数据库】目标 {} 已就绪：public.orders", e.getKey());
                } else {
                    initTargetTables(c);
                    log.info("【模拟 Oracle】目标 {} 已就绪：ORDER_SYNC.ORDERS / ORDER_SYNC.ORDER_ITEM / ORDER_SYNC.MEMBER", e.getKey());
                }
                done++;
            } catch (SQLException ex) {
                throw new IllegalStateException("初始化模拟 Oracle 失败: " + e.getKey(), ex);
            }
        }
        if (done > 0) {
            log.info("演示数据已就绪，可直接执行： curl -X POST 'http://127.0.0.1:18080/ops/run?task=order-migration'");
        }
    }

    private static boolean isH2(String url) {
        return url != null && url.startsWith("jdbc:h2:");
    }

    // ---------------- 源库：模拟高斯（PostgreSQL 语法） ----------------

    private void initSourceTables(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS public.orders ("
                    + " order_id VARCHAR(40) PRIMARY KEY,"
                    + " order_no VARCHAR(64),"
                    + " amount NUMERIC(10,2),"
                    + " order_date DATE)");
            s.execute("CREATE TABLE IF NOT EXISTS public.order_item ("
                    + " item_id VARCHAR(40) PRIMARY KEY,"
                    + " order_id VARCHAR(40),"
                    + " sku VARCHAR(64),"
                    + " qty INT,"
                    + " price NUMERIC(10,2))");
            s.execute("CREATE TABLE IF NOT EXISTS public.member ("
                    + " member_id BIGINT PRIMARY KEY,"
                    + " nickname VARCHAR(64),"
                    + " level INT,"
                    + " reg_date DATE)");
        }
    }

    /** 演示用的 UUID：定长、可排序，方便看游标翻页效果 */
    private static String uuid(int n) {
        return String.format("00000000-0000-4000-8000-%012d", n);
    }

    /** 业务日期都相对"昨天"，保证默认目标日期（昨天）一定能捞到 */
    private void seedSourceData(Connection c) throws SQLException {
        LocalDate yesterday = LocalDate.now().minusDays(1);
        LocalDate old = LocalDate.now().minusDays(5);

        if (isEmpty(c, "public.orders")) {
            insertOrder(c, uuid(1), "SO-001", "100.00", yesterday);
            insertOrder(c, uuid(2), "SO-002", "200.00", yesterday);
            insertOrder(c, uuid(3), "SO-003", "300.00", yesterday);
            // 不是目标日期：用来验证按业务日期过滤
            insertOrder(c, uuid(9), "SO-OLD", "900.00", old);
        }
        if (isEmpty(c, "public.order_item")) {
            insertItem(c, uuid(11), uuid(1), "SKU-A", 2, "50.00");
            insertItem(c, uuid(12), uuid(1), "SKU-B", 1, "20.00");
            insertItem(c, uuid(21), uuid(2), "SKU-C", 3, "15.00");
            // 父单不在目标日期：子表也不应被同步
            insertItem(c, uuid(99), uuid(9), "SKU-X", 1, "9.99");
        }
        if (isEmpty(c, "public.member")) {
            insertMember(c, 101L, "alice", 1, yesterday);
            insertMember(c, 102L, "bob", 2, yesterday);
            insertMember(c, 999L, "old-user", 1, old);
        }
    }

    private void insertOrder(Connection c, String id, String no, String amount,
                             LocalDate orderDate) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO public.orders (order_id, order_no, amount, order_date) VALUES (?,?,?,?)")) {
            ps.setString(1, id);
            ps.setString(2, no);
            ps.setBigDecimal(3, new BigDecimal(amount));
            ps.setDate(4, java.sql.Date.valueOf(orderDate));
            ps.executeUpdate();
        }
    }

    private void insertItem(Connection c, String itemId, String orderId, String sku, int qty,
                            String price) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO public.order_item (item_id, order_id, sku, qty, price) VALUES (?,?,?,?,?)")) {
            ps.setString(1, itemId);
            ps.setString(2, orderId);
            ps.setString(3, sku);
            ps.setInt(4, qty);
            ps.setBigDecimal(5, new BigDecimal(price));
            ps.executeUpdate();
        }
    }

    private void insertMember(Connection c, long id, String nickname, int level,
                              LocalDate regDate) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO public.member (member_id, nickname, level, reg_date) VALUES (?,?,?,?)")) {
            ps.setLong(1, id);
            ps.setString(2, nickname);
            ps.setInt(3, level);
            ps.setDate(4, java.sql.Date.valueOf(regDate));
            ps.executeUpdate();
        }
    }

    // ---------------- 目标库：模拟 Oracle（Oracle 语法） ----------------

    private void initTargetTables(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute("CREATE SCHEMA IF NOT EXISTS ORDER_SYNC");
            s.execute("CREATE TABLE IF NOT EXISTS ORDER_SYNC.ORDERS ("
                    + " ORDER_ID VARCHAR2(40) PRIMARY KEY,"
                    + " ORDER_NO VARCHAR2(64),"
                    + " AMOUNT NUMBER(10,2),"
                    + " ORDER_DATE DATE)");
            s.execute("CREATE TABLE IF NOT EXISTS ORDER_SYNC.ORDER_ITEM ("
                    + " ITEM_ID VARCHAR2(40) PRIMARY KEY,"
                    + " ORDER_ID VARCHAR2(40),"
                    + " SKU VARCHAR2(64),"
                    + " QTY NUMBER(9),"
                    + " PRICE NUMBER(10,2))");
            s.execute("CREATE TABLE IF NOT EXISTS ORDER_SYNC.MEMBER ("
                    + " MEMBER_ID NUMBER(19) PRIMARY KEY,"
                    + " NICKNAME VARCHAR2(64),"
                    + " LEVEL_NO NUMBER(9),"
                    + " REG_DATE DATE)");
        }
    }

    // ---------------- 源库：模拟 Oracle（ORD_SRC.ORDERS） ----------------

    private void initOracleSourceTables(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute("CREATE SCHEMA IF NOT EXISTS ORD_SRC");
            s.execute("CREATE TABLE IF NOT EXISTS ORD_SRC.ORDERS ("
                    + " ORDER_ID VARCHAR2(40) PRIMARY KEY,"
                    + " ORDER_NO VARCHAR2(64),"
                    + " AMOUNT NUMBER(10,2),"
                    + " ORDER_DATE DATE)");
        }
    }

    private void seedOracleSourceData(Connection c) throws SQLException {
        if (!isEmpty(c, "ORD_SRC.ORDERS")) {
            return;
        }
        LocalDate yesterday = LocalDate.now().minusDays(1);
        LocalDate old = LocalDate.now().minusDays(5);
        insertOracleOrder(c, uuid(1), "ORA-001", "100.00", yesterday);
        insertOracleOrder(c, uuid(2), "ORA-002", "200.00", yesterday);
        insertOracleOrder(c, uuid(3), "ORA-003", "300.00", yesterday);
        insertOracleOrder(c, uuid(9), "ORA-OLD", "900.00", old);
    }

    private void insertOracleOrder(Connection c, String id, String no, String amount,
                                   LocalDate orderDate) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO ORD_SRC.ORDERS (ORDER_ID, ORDER_NO, AMOUNT, ORDER_DATE) VALUES (?,?,?,?)")) {
            ps.setString(1, id);
            ps.setString(2, no);
            ps.setBigDecimal(3, new BigDecimal(amount));
            ps.setDate(4, java.sql.Date.valueOf(orderDate));
            ps.executeUpdate();
        }
    }

    // ---------------- 目标库：模拟高斯（public.orders，无 MERGE） ----------------

    private void initGaussTargetTables(Connection c) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute("CREATE TABLE IF NOT EXISTS public.orders ("
                    + " order_id VARCHAR(40) PRIMARY KEY,"
                    + " order_no VARCHAR(64),"
                    + " amount NUMERIC(10,2),"
                    + " order_date DATE)");
        }
    }

    private static boolean isEmpty(Connection c, String table) throws SQLException {
        try (Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM " + table)) {
            return rs.next() && rs.getInt(1) == 0;
        }
    }
}

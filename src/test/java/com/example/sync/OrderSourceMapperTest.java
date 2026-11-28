package com.example.sync;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.List;

import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.type.JdbcType;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.alibaba.druid.pool.DruidDataSource;
import com.example.sync.config.SqlTemplates;
import com.example.sync.core.Mybatis;
import com.example.sync.mapper.OrderSourceMapper;
import com.example.sync.model.Order;

/**
 * 验证"按业务日期取数 + 主键游标翻页"的固定 SQL。
 * 用 H2 的 PostgreSQL 模式模拟源库，走 mybatis-spring 的 SqlSessionTemplate。
 */
class OrderSourceMapperTest {

    private static final LocalDate TARGET = LocalDate.of(2026, 11, 20);

    /** 定长 UUID，方便断言游标顺序 */
    private static final String ID1 = "00000000-0000-4000-8000-000000000001";
    private static final String ID2 = "00000000-0000-4000-8000-000000000002";
    private static final String ID3 = "00000000-0000-4000-8000-000000000003";
    private static final String ID4 = "00000000-0000-4000-8000-000000000004";
    private static final String ID5 = "00000000-0000-4000-8000-000000000005";

    private static DruidDataSource ds;
    private static SqlTemplates.Db db;

    @BeforeAll
    static void setUp() throws Exception {
        ds = new DruidDataSource();
        ds.setDriverClassName("org.h2.Driver");
        ds.setUrl("jdbc:h2:mem:orders;MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        ds.setUsername("sa");
        ds.setPassword("");
        ds.setInitialSize(0);
        ds.setValidationQuery("SELECT 1");

        try (Connection c = ds.getConnection(); Statement s = c.createStatement()) {
            s.execute("CREATE TABLE public.orders (order_id VARCHAR(40) PRIMARY KEY, order_no VARCHAR(64), "
                    + "amount NUMERIC(10,2), order_date DATE)");
            s.execute("INSERT INTO public.orders VALUES ('" + ID1 + "', 'NO-1', 10.50, DATE '2026-11-20')");
            s.execute("INSERT INTO public.orders VALUES ('" + ID2 + "', 'NO-2', 10.50, DATE '2026-11-20')");
            s.execute("INSERT INTO public.orders VALUES ('" + ID3 + "', 'NO-3', 10.50, DATE '2026-11-20')");
            s.execute("INSERT INTO public.orders VALUES ('" + ID4 + "', 'BEFORE', 1.00, DATE '2026-11-19')");
            s.execute("INSERT INTO public.orders VALUES ('" + ID5 + "', 'AFTER', 2.00, DATE '2026-11-21')");
        }

        Configuration cfg = new Configuration();
        cfg.setJdbcTypeForNull(JdbcType.NULL);
        cfg.setMapUnderscoreToCamelCase(true);
        cfg.addMapper(OrderSourceMapper.class);

        SqlSessionFactoryBean bean = new SqlSessionFactoryBean();
        bean.setDataSource(ds);
        bean.setConfiguration(cfg);
        SqlSessionFactory factory = bean.getObject();
        SqlSessionTemplate read = new SqlSessionTemplate(factory);
        DataSourceTransactionManager txManager = new DataSourceTransactionManager(ds);
        db = new SqlTemplates.Db(read, read, new TransactionTemplate(txManager));
    }

    @AfterAll
    static void tearDown() {
        if (ds != null) {
            ds.close();
        }
    }

    private static List<Order> page(LocalDate date, String cursorId, int limit) {
        return Mybatis.read(db,
                session -> session.getMapper(OrderSourceMapper.class).page(date, cursorId, limit));
    }

    @Test
    void only_target_date_rows_are_returned() {
        List<Order> rows = page(TARGET, null, 100);

        assertThat(rows).hasSize(3);
        assertThat(rows).extracting(Order::getOrderId).containsExactly(ID1, ID2, ID3);
        assertThat(rows.get(0).getOrderNo()).isEqualTo("NO-1");
        assertThat(rows.get(0).getOrderDate()).isEqualTo(TARGET);
    }

    @Test
    void cursor_paging_walks_all_rows_without_duplicates() {
        String cursorId = null;
        int pages = 0;
        int rows = 0;
        String lastId = "";

        while (true) {
            List<Order> page = page(TARGET, cursorId, 2);
            if (page.isEmpty()) {
                break;
            }
            pages++;
            rows += page.size();
            for (Order o : page) {
                assertThat(o.getOrderId()).isGreaterThan(lastId);
                lastId = o.getOrderId();
            }
            if (page.size() < 2) {
                break;
            }
            cursorId = page.get(page.size() - 1).getOrderId();
        }

        assertThat(rows).isEqualTo(3);
        assertThat(pages).isEqualTo(2);
        assertThat(lastId).isEqualTo(ID3);
    }

    @Test
    void other_dates_are_excluded() {
        assertThat(page(LocalDate.of(2026, 11, 21), null, 100))
                .extracting(Order::getOrderId).containsExactly(ID5);
    }
}

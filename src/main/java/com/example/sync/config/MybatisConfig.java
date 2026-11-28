package com.example.sync.config;

import java.util.LinkedHashMap;
import java.util.Map;

import javax.sql.DataSource;

import org.apache.ibatis.session.ExecutorType;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.type.JdbcType;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.sync.mapper.GaussOrderTargetMapper;
import com.example.sync.mapper.MemberSourceMapper;
import com.example.sync.mapper.MemberTargetMapper;
import com.example.sync.mapper.OrderItemSourceMapper;
import com.example.sync.mapper.OrderItemTargetMapper;
import com.example.sync.mapper.OracleOrderSourceMapper;
import com.example.sync.mapper.OrderSourceMapper;
import com.example.sync.mapper.OrderTargetMapper;

/**
 * 多数据源的 MyBatis-Spring 装配。
 *
 * <p>为什么不用 {@code mybatis-spring-boot-starter} 的自动配置：
 * 那个自动配置只认<b>一个</b> DataSource。本工程每个源/目标都有自己的连接池，
 * 所以手工为每个库建一套：
 * <pre>
 *   SqlSessionFactoryBean → SqlSessionFactory
 *        ├─ SqlSessionTemplate(SIMPLE)  → 查询
 *        ├─ SqlSessionTemplate(BATCH)   → 批量写
 *        └─ DataSourceTransactionManager → TransactionTemplate → 提交/回滚
 * </pre>
 * 事务完全交给 Spring 的 {@link TransactionTemplate}，不再手写 commit/rollback。
 *
 * <p><b>新增表时</b>：把新的 Mapper 接口加进 {@link #binding(String, DataSource)} 里的
 * {@code cfg.addMapper(...)}，否则运行期会报 "Invalid bound statement"。
 */
@Configuration
public class MybatisConfig {

    /**
     * 构建所有库的绑定。
     * <p>这里只建 factory，不建连接；真正连库发生在第一次执行 SQL 时（Druid 懒建连）。
     */
    @Bean
    public SqlTemplates sqlTemplates(DataSources dataSources, SyncProperties props) {
        Map<String, SqlTemplates.Db> sources = new LinkedHashMap<String, SqlTemplates.Db>();
        for (String name : props.getSources().keySet()) {
            sources.put(name, binding(name, dataSources.source(name)));
        }
        Map<String, SqlTemplates.Db> targets = new LinkedHashMap<String, SqlTemplates.Db>();
        for (String name : props.getTargets().keySet()) {
            targets.put(name, binding(name, dataSources.target(name)));
        }
        return new SqlTemplates(sources, targets);
    }

    /**
     * 给一个数据源建 MyBatis 绑定。
     *
     * @param name 源/目标的名字，只用于日志与标识
     * @param ds   该库的连接池
     */
    private SqlTemplates.Db binding(String name, DataSource ds) {
        org.apache.ibatis.session.Configuration cfg = new org.apache.ibatis.session.Configuration();

        // 下划线列名 -> 驼峰属性（order_id -> orderId）
        cfg.setMapUnderscoreToCamelCase(true);
        // Oracle 对 setNull(Types.OTHER) 不友好，MyBatis 默认 jdbcTypeForNull=OTHER，会踩 ORA-17004
        cfg.setJdbcTypeForNull(JdbcType.NULL);
        // 单条语句最长 600 秒。这是"卡死在某个 SQL 上"的第一道防线；
        // 第二道是 TaskRunner 里的任务级超时。
        cfg.setDefaultStatementTimeout(600);

        // 显式注册 Mapper：没注册的接口在 getMapper 时会抛 "Type interface is not known to the MapperRegistry"
        cfg.addMapper(OrderSourceMapper.class);
        cfg.addMapper(OrderTargetMapper.class);
        cfg.addMapper(OrderItemSourceMapper.class);
        cfg.addMapper(OrderItemTargetMapper.class);
        cfg.addMapper(MemberSourceMapper.class);
        cfg.addMapper(MemberTargetMapper.class);
        cfg.addMapper(OracleOrderSourceMapper.class);
        cfg.addMapper(GaussOrderTargetMapper.class);

        SqlSessionFactoryBean bean = new SqlSessionFactoryBean();
        bean.setDataSource(ds);
        bean.setConfiguration(cfg);

        SqlSessionFactory factory;
        try {
            factory = bean.getObject();
        } catch (Exception e) {
            throw new IllegalStateException("初始化 SqlSessionFactory 失败: " + name, e);
        }

        SqlSessionTemplate read = new SqlSessionTemplate(factory, ExecutorType.SIMPLE);
        SqlSessionTemplate batch = new SqlSessionTemplate(factory, ExecutorType.BATCH);

        DataSourceTransactionManager txManager = new DataSourceTransactionManager(ds);
        TransactionTemplate tx = new TransactionTemplate(txManager);

        return new SqlTemplates.Db(read, batch, tx);
    }
}

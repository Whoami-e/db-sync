package com.example.sync.core;

import java.util.function.Consumer;
import java.util.function.Function;

import org.apache.ibatis.session.SqlSession;

import com.example.sync.config.SqlTemplates;

/**
 * MyBatis 会话与事务的统一入口（基于 mybatis-spring）。
 *
 * <p>两条路径：
 * <ul>
 *   <li>{@link #read}：{@code SqlSessionTemplate(SIMPLE)}，不在事务里时每条语句自动提交；</li>
 *   <li>{@link #write}：{@code TransactionTemplate} 包住 {@code SqlSessionTemplate(BATCH)}，
 *       逐行累积、{@code flushStatements()} 下发给连接，最后由事务模板统一 commit；
 *       抛异常则整批回滚。</li>
 * </ul>
 *
 * <p>为什么 BATCH 必须包事务：{@code SqlSessionTemplate} 在没有事务时每次调用都会新开并关闭会话，
 * BATCH 攒的语句会丢；包在事务里才会复用同一个事务绑定的会话。
 *
 * <p>{@code SqlSessionTemplate} 本身实现了 {@link SqlSession}，所以这里直接把它当会话用。
 */
public final class Mybatis {

    private Mybatis() {
    }

    /** 查询：不需要显式事务 */
    public static <T> T read(SqlTemplates.Db db, Function<SqlSession, T> work) {
        return work.apply(db.getRead());
    }

    /** 批量写：一批一个事务，失败整批回滚 */
    public static void write(SqlTemplates.Db db, Consumer<SqlSession> work) {
        db.getTx().execute(status -> {
            work.accept(db.getBatch());
            // 把攒着的语句真正发给数据库；提交由 TransactionTemplate 完成
            db.getBatch().flushStatements();
            return null;
        });
    }
}

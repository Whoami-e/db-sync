package com.example.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;

import org.junit.jupiter.api.Test;

import com.alibaba.druid.pool.DruidDataSource;

import com.example.sync.config.DataSources;
import com.example.sync.config.PasswordResolver;
import com.example.sync.config.SyncProperties;

/**
 * Spring Boot 对解析不了的 ${ENV} 不会报错，而是保留字面量。
 * 这个测试保证 DataSources 会主动拦住这种情况，避免拿 "${XXX}" 去连库。
 */
class DataSourcesValidationTest {

    private static String[] newKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(1024);
        KeyPair pair = generator.generateKeyPair();
        return new String[] {
                Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()),
                Base64.getEncoder().encodeToString(pair.getPrivate().getEncoded())
        };
    }

    /** 两个源库用各自的密钥对，互不通用的公钥也能正常工作 */
    @Test
    void each_database_uses_its_own_key() throws Exception {
        SyncProperties props = new SyncProperties();

        String[] a = newKeyPair();
        SyncProperties.Source s1 = new SyncProperties.Source();
        s1.setUrl("jdbc:h2:mem:db1");
        s1.setUsername("sa");
        s1.setPasswordPublicKey(a[0]);
        s1.setPassword(PasswordResolver.encrypt(a[1], "pwd1"));
        s1.setDriver("org.h2.Driver");
        props.getSources().put("gauss", s1);

        String[] b = newKeyPair();
        SyncProperties.Target t1 = new SyncProperties.Target();
        t1.setUrl("jdbc:h2:mem:db2");
        t1.setUsername("sa");
        t1.setPasswordPublicKey(b[0]);
        t1.setPassword(PasswordResolver.encrypt(b[1], "pwd2"));
        t1.setDriver("org.h2.Driver");
        props.getTargets().put("oracle", t1);

        DataSources ds = new DataSources(props);
        try {
            assertThat(((DruidDataSource) ds.source("gauss")).getPassword()).isEqualTo("pwd1");
            assertThat(((DruidDataSource) ds.target("oracle")).getPassword()).isEqualTo("pwd2");
        } finally {
            ds.destroy();
        }
    }

    /** 非 H2 库忘了填密码，启动就失败 */
    @Test
    void empty_password_on_real_db_fails_fast() {
        SyncProperties props = new SyncProperties();

        SyncProperties.Source source = new SyncProperties.Source();
        source.setUrl("jdbc:postgresql://127.0.0.1:5432/biz");
        source.setUsername("sync_ro");
        source.setPassword("");
        source.setDriver("org.postgresql.Driver");
        props.getSources().put("gauss", source);

        SyncProperties.Target target = new SyncProperties.Target();
        target.setUrl("jdbc:h2:mem:x");
        target.setUsername("sa");
        target.setPassword("");
        target.setDriver("org.h2.Driver");
        props.getTargets().put("oracle", target);

        assertThatThrownBy(() -> new DataSources(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("非 H2 数据库必须配置密码");
    }

    @Test
    void unresolved_placeholder_fails_fast() {
        SyncProperties props = new SyncProperties();

        SyncProperties.Source source = new SyncProperties.Source();
        source.setUrl("${DB_PASSWORD}");
        source.setUsername("u");
        source.setPassword("p");
        source.setDriver("org.h2.Driver");
        props.getSources().put("gauss", source);

        SyncProperties.Target target = new SyncProperties.Target();
        target.setUrl("jdbc:h2:mem:x");
        target.setUsername("sa");
        target.setPassword("");
        target.setDriver("org.h2.Driver");
        props.getTargets().put("oracle", target);

        assertThatThrownBy(() -> new DataSources(props))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未解析")
                .hasMessageContaining("DB_PASSWORD");
    }
}

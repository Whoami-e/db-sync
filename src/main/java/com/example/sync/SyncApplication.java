package com.example.sync;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

import com.example.sync.config.SyncProperties;

/**
 * 应用入口。
 *
 * <p>启动过程分四步（详见 docs/FLOW.md）：
 * <ol>
 *   <li>{@link SyncProperties} 绑定 application.yml + application-{profile}.yml；</li>
 *   <li>{@code DataSources} 为每个源/目标建 Druid 池（initialSize=0，启动不建物理连接）；</li>
 *   <li>{@code MybatisConfig} 为每个源/目标建 SqlSessionFactory；</li>
 *   <li>{@code TaskRunner} 收集 Job 并校验、排序，{@code DynamicCronConfig} 注册调度。</li>
 * </ol>
 *
 * <p>为什么排除 {@link DataSourceAutoConfiguration}：
 * 本工程自己管理多个 DataSource（不在 Spring 容器里注册 DataSource Bean），
 * 如果不禁用 Spring Boot 的单数据源自动装配，它会因为找不到 spring.datasource.url 而启动失败。
 */
@SpringBootApplication(exclude = DataSourceAutoConfiguration.class)
@EnableScheduling
@EnableConfigurationProperties(SyncProperties.class)
public class SyncApplication {

    public static void main(String[] args) {
        SpringApplication.run(SyncApplication.class, args);
    }
}

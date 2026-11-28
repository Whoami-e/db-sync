package com.example.sync.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.alibaba.druid.support.http.StatViewServlet;

/** Druid 监控页 /druid/*，默认只允许本机访问 */
@Configuration
public class DruidStatConfig {

    @Bean
    @ConditionalOnProperty(prefix = "sync.druid", name = "stat-view-servlet", havingValue = "true")
    public ServletRegistrationBean<StatViewServlet> druidStatView(SyncProperties props) {
        SyncProperties.Druid d = props.getDruid();
        ServletRegistrationBean<StatViewServlet> bean =
                new ServletRegistrationBean<>(new StatViewServlet(), "/druid/*");
        bean.addInitParameter("allow", d.getStatViewAllow());
        bean.addInitParameter("loginUsername", d.getStatViewUsername());
        bean.addInitParameter("loginPassword", d.getStatViewPassword());
        bean.addInitParameter("resetEnable", "false");
        return bean;
    }
}


package com.aiops;

import com.aiops.config.AppProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
/** 整个后端的启动入口。 */
@SpringBootApplication
@ConfigurationPropertiesScan
@org.springframework.scheduling.annotation.EnableScheduling
@EnableJpaRepositories(basePackages = "com.aiops", considerNestedRepositories = true)
public class AiopsApplication {
    public static void main(String[] args) {
        if (args.length > 0 && "maintenance".equals(args[0])) {
            System.exit(com.aiops.maintenance.MaintenanceCommand.run(args));
        }
        SpringApplication.run(AiopsApplication.class, args);
    }

    // 嵌套配置对象不是独立组件，注册成 bean 供按类型注入。
    @Bean
    public AppProperties.Credential credentialProperties(AppProperties props) {
        return props.getCredential();
    }

    @Bean
    public AppProperties.Jwt jwtProperties(AppProperties props) {
        return props.getJwt();
    }

    @Bean
    public AppProperties.Llm llmProperties(AppProperties props) {
        return props.getLlm();
    }

    @Bean
    public AppProperties.Agent agentProperties(AppProperties props) {
        return props.getAgent();
    }
}

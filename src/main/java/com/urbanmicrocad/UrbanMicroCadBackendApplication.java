package com.urbanmicrocad;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;

@MapperScan("com.urbanmicrocad.**.mapper")
@EnableScheduling
@SpringBootApplication
public class UrbanMicroCadBackendApplication {

    public static void main(String[] args) {
        SpringApplication application = new SpringApplication(UrbanMicroCadBackendApplication.class);
        application.addInitializers(context -> {
            CloudDevelopment.configure(context.getEnvironment(), java.nio.file.Path.of("").toAbsolutePath());
            validateConfiguration(context.getEnvironment());
        });
        application.run(args);
    }

    // Check resolved profile values before any connection pool or web server starts.
    static void validateConfiguration(Environment environment) {
        List<String> missing = new ArrayList<>();
        for (String key : List.of("url", "username", "password")) {
            if (!StringUtils.hasText(environment.getProperty("spring.datasource." + key))) {
                missing.add("SPRING_DATASOURCE_" + key.toUpperCase(java.util.Locale.ROOT));
            }
        }
        if (!StringUtils.hasText(environment.getProperty("app.jwt.secret"))) {
            missing.add("JWT_SECRET");
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Missing required configuration: " + String.join(", ", missing));
        }
    }
}

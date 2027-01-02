package com.urbanmicrocad;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CloudDevelopmentTest {
    @TempDir Path workspace;

    @Test
    void workspaceOptInAndFailureDoNotReplaceTestOrProduction() throws IOException {
        var cwd = Files.createDirectory(workspace.resolve("Backend"));
        var env = new MockEnvironment().withProperty("spring.datasource.url", "unconfigured");
        CloudDevelopment.configure(env, cwd);
        assertThat(env.getProperty("app.cloud-development")).isNull();
        env.setActiveProfiles("cloud");
        assertThatIllegalStateException().isThrownBy(() -> CloudDevelopment.configure(env, cwd));
        Files.createDirectories(workspace.resolve(".local/cloud"));
        for (String profile : new String[]{"test", "prod", "p01"}) {
            env.setActiveProfiles(profile);
            CloudDevelopment.configure(env, cwd);
            assertThat(env.getProperty("spring.datasource.url")).isEqualTo("unconfigured");
        }
        env.setActiveProfiles("test", "cloud");
        assertThatIllegalStateException().isThrownBy(() -> CloudDevelopment.configure(env, cwd));
        env.setActiveProfiles();
        assertThatIllegalStateException().isThrownBy(() -> CloudDevelopment.configure(env, cwd));
    }

    @Test
    void cloudRequiresVerifiedPoolAndOverridesLocalDefaults() {
        var env = new MockEnvironment().withProperty("spring.datasource.url", "local");
        Properties properties = new Properties();
        properties.setProperty("pool", "localhost");
        properties.setProperty("project", "a".repeat(20));
        properties.setProperty("password", "A".repeat(64));
        properties.setProperty("jwt", "B".repeat(96));
        Path ca = workspace.resolve("root ca.crt");
        assertThatIllegalStateException().isThrownBy(() -> CloudDevelopment.apply(env, properties, ca));
        properties.setProperty("pool", "aws-0-test-1.pooler.supabase.com");
        CloudDevelopment.apply(env, properties, ca);
        assertThat(env.getProperty("spring.datasource.url")).contains(":6543/postgres?", "sslmode=verify-full",
                "sslrootcert=", "prepareThreshold=0").doesNotContain("local", "A".repeat(64));
        assertThat(env.getProperty("server.address")).isEqualTo("127.0.0.1");
        assertThat(env.getProperty("server.port")).isEqualTo("58439");
    }

    @Test
    void refuseWrongIdentityAndRecheckHealth() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForObject(anyString(), eq(Boolean.class))).thenReturn(false, true, false);
        assertThatIllegalStateException().isThrownBy(() -> new CloudDatabaseHealthIndicator(jdbc));
        var health = new CloudDatabaseHealthIndicator(jdbc);
        assertThat(health.health().getStatus().getCode()).isEqualTo("DOWN");
    }
}

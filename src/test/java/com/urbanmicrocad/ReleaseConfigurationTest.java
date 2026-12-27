package com.urbanmicrocad;

import com.urbanmicrocad.common.security.JwtProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.FileSystemResource;
import org.springframework.mock.env.MockEnvironment;

import java.util.Properties;

import static com.urbanmicrocad.UrbanMicroCadBackendApplication.validateConfiguration;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

class ReleaseConfigurationTest {
    @Test
    void reportsAllMissingSettingsWithoutPrintingSuppliedValues() {
        MockEnvironment env = new MockEnvironment();
        assertThatIllegalStateException().isThrownBy(() -> validateConfiguration(env))
                .withMessageContaining("SPRING_DATASOURCE_URL, SPRING_DATASOURCE_USERNAME, SPRING_DATASOURCE_PASSWORD, JWT_SECRET");

        env.withProperty("spring.datasource.url", "private-url")
                .withProperty("spring.datasource.username", "  ")
                .withProperty("spring.datasource.password", "private-password")
                .withProperty("app.jwt.secret", " ".repeat(32));
        assertThatIllegalStateException().isThrownBy(() -> validateConfiguration(env))
                .withMessage("Missing required configuration: SPRING_DATASOURCE_USERNAME, JWT_SECRET");
        env.withProperty("spring.datasource.username", "user")
                .withProperty("app.jwt.secret", "x".repeat(32));
        validateConfiguration(env);
    }

    @Test
    void rejectsBlankAndShortSecretsWithoutEchoingThem() {
        JwtProperties jwt = new JwtProperties();
        jwt.setExpiresMinutes(60);
        for (String value : new String[]{" ".repeat(32), "x".repeat(31)}) {
            jwt.setSecret(value);
            assertThatIllegalStateException().isThrownBy(jwt::validate)
                    .withMessage("JWT_SECRET must be configured with at least 32 characters");
        }
    }

    @Test
    void releaseAndExampleHaveNoCredentialDefaults() {
        Properties base = load("src/main/resources/application.yml");
        Properties example = load("application-local.yml.example");
        Properties prod = load("src/main/resources/application-prod.yml");
        checkSetting(base, example, prod, "spring.datasource.url", "SPRING_DATASOURCE_URL");
        checkSetting(base, example, prod, "spring.datasource.username", "SPRING_DATASOURCE_USERNAME");
        checkSetting(base, example, prod, "spring.datasource.password", "SPRING_DATASOURCE_PASSWORD");
        checkSetting(base, example, prod, "app.jwt.secret", "JWT_SECRET");
    }

    private static void checkSetting(Properties base, Properties example, Properties prod, String key, String variable) {
        String placeholder = "${" + variable + ":}";
        // Avoid including raw property values in a failing assertion or build log.
        assertThat(placeholder.equals(base.getProperty(key))).as("base %s", key).isTrue();
        assertThat(placeholder.equals(example.getProperty(key))).as("example %s", key).isTrue();
        assertThat(prod.containsKey(key)).as("prod override %s", key).isFalse();
    }

    @Test
    void composeRequiresExplicitSecrets() {
        Properties compose = load("docker-compose.yml");
        assertThat("prod,redis".equals(compose.getProperty("services.app.environment.SPRING_PROFILES_ACTIVE")))
                .as("Compose profiles").isTrue();
        String db = compose.getProperty("services.db.environment.POSTGRES_PASSWORD", "");
        String app = compose.getProperty("services.app.environment.SPRING_DATASOURCE_PASSWORD", "");
        String jwt = compose.getProperty("services.app.environment.JWT_SECRET", "");
        assertThat(db.startsWith("${POSTGRES_PASSWORD:?") && db.equals(app)).as("database password").isTrue();
        assertThat(jwt.startsWith("${JWT_SECRET:?")).as("JWT secret").isTrue();
    }

    @Test
    void freshDatabaseRequiresExplicitImageAndExistingReadOnlySchema() {
        Properties fresh = load("docker-compose.fresh.yml");
        assertThat(fresh.getProperty("services.db.image")).startsWith("${Q02_POSTGIS_IMAGE:?");
        String mount = "services.db.volumes[0].";
        assertThat(fresh.getProperty(mount + "source")).startsWith("${Q02_INIT_SQL:?");
        assertThat(fresh.getProperty(mount + "target")).isEqualTo("/docker-entrypoint-initdb.d/90-urbanmicro.sql");
        assertThat(fresh.getProperty(mount + "read_only")).isEqualTo("true");
        assertThat(fresh.getProperty(mount + "bind.create_host_path")).isEqualTo("false");
        assertThat(fresh.getProperty("services.db.healthcheck.test[1]"))
                .contains("trg_project_version_increment", "user_id FROM prj_template");
    }

    private static Properties load(String path) {
        YamlPropertiesFactoryBean yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new FileSystemResource(path));
        return yaml.getObject();
    }
}

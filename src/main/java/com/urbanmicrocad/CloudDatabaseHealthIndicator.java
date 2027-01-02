package com.urbanmicrocad;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "app.cloud-development", havingValue = "true")
final class CloudDatabaseHealthIndicator implements HealthIndicator {
    private final JdbcTemplate jdbc;

    CloudDatabaseHealthIndicator(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        if (!matches()) throw new IllegalStateException("Unexpected cloud database, role or schema");
    }

    private boolean matches() {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT current_database() = 'postgres' AND current_user = 'urbanmicro_manual'
                   AND current_schemas(false) = ARRAY['urbanmicro','extensions']::name[]
                   AND to_regclass('prj_template') = 'urbanmicro.prj_template'::regclass
                   AND has_table_privilege(current_user, 'urbanmicro.prj_template', 'SELECT')
                   AND NOT has_table_privilege(current_user, 'public.prj_template', 'SELECT')
                """, Boolean.class));
    }

    @Override
    public Health health() {
        return matches() ? Health.up().build() : Health.down().build();
    }
}

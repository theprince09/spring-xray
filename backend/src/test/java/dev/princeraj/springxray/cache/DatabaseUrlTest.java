package dev.princeraj.springxray.cache;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class DatabaseUrlTest {

    @Test
    void neonStyleUrl() {
        DatabaseUrl u = DatabaseUrl.parse(
                "postgresql://prince:p%40ss@ep-cool-1234.ap-southeast-1.aws.neon.tech/xray?sslmode=require&channel_binding=require");
        assertThat(u.jdbcUrl()).isEqualTo("jdbc:postgresql://ep-cool-1234.ap-southeast-1.aws.neon.tech/xray?sslmode=require");
        assertThat(u.username()).isEqualTo("prince");
        assertThat(u.password()).isEqualTo("p@ss");
    }

    @Test
    void addsSslWhenMissingAndKeepsPort() {
        DatabaseUrl u = DatabaseUrl.parse("postgres://u:p@localhost:5433/db");
        assertThat(u.jdbcUrl()).isEqualTo("jdbc:postgresql://localhost:5433/db?sslmode=require");
    }

    @Test
    void jdbcUrlPassesThrough() {
        assertThat(DatabaseUrl.parse("jdbc:postgresql://h/db?user=a").jdbcUrl()).isEqualTo("jdbc:postgresql://h/db?user=a");
    }

    @Test
    void rejectsOtherSchemes() {
        assertThatThrownBy(() -> DatabaseUrl.parse("mysql://h/db")).isInstanceOf(IllegalArgumentException.class);
    }
}

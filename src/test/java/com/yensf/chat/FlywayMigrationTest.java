package com.yensf.chat;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** Schema comes from Flyway (V1+V2), Hibernate only validates (ddl-auto: validate). */
@SpringBootTest
class FlywayMigrationTest {
    @Autowired Flyway flyway;
    @Autowired JdbcTemplate jdbc;

    @Test
    void migrationsAppliedAndInboxColumnExists() {
        var applied = flyway.info().applied();
        assertThat(applied).extracting(i -> i.getVersion().getVersion()).contains("1", "2", "3");
        Integer inbox = jdbc.queryForObject(
                "select count(*) from information_schema.columns "
                        + "where lower(table_name)='room_members' and lower(column_name)='inbox_status'",
                Integer.class);
        assertThat(inbox).isEqualTo(1);
    }
}

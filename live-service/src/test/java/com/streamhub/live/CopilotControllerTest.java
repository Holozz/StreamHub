package com.streamhub.live;

import java.time.Instant;
import java.util.List;
import com.streamhub.common.api.BusinessException;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers(disabledWithoutDocker = true)
class CopilotControllerTest {
    @Container static final GenericContainer<?> MYSQL = new GenericContainer<>("mysql:8.4")
            .withEnv("MYSQL_ROOT_PASSWORD", "test-root").withEnv("MYSQL_ROOT_HOST", "%")
            .withEnv("MYSQL_DATABASE", "streamhub").withExposedPorts(3306);

    @Test void grantsAndReplay() {
        String url = "jdbc:mysql://" + MYSQL.getHost() + ":" + MYSQL.getMappedPort(3306)
                + "/streamhub?serverTimezone=UTC&allowPublicKeyRetrieval=true&useSSL=false";
        Flyway.configure().dataSource(url, "root", "test-root").connectRetries(30).load().migrate();
        var db = new JdbcTemplate(new DriverManagerDataSource(url, "root", "test-root"));
        db.update("INSERT INTO live_room(id,anchor_id,title) VALUES(4200,1700,'test')");
        db.update("""
                INSERT INTO live_session(id,room_id,started_at,ended_at) VALUES
                (5010,4200,'2026-01-01 10:00:00','2026-01-01 10:10:00'),
                (5020,4200,'2026-01-01 10:12:00','2026-01-01 10:20:00')
                """);
        var api = new CopilotController(db, "scope", "sync", "4200");
        assertThat(api.latestSession(4200, 1700).sessionId()).isEqualTo("5020");
        assertThatThrownBy(() -> api.latestSession(4200, 1701)).isInstanceOf(BusinessException.class);
        var query = new CopilotController.Query("1700", "4200", List.of("5010"), List.of("danmaku"),
                Instant.parse("2026-01-01T11:00:00Z"));
        assertThatThrownBy(() -> api.scope(null, query)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> api.scope("Bearer sync", query)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> api.scope("Bearer scope", new CopilotController.Query(
                "1701", "4200", List.of("5010"), List.of(), query.as_of()))).isInstanceOf(BusinessException.class);
        assertThat(api.scope("Bearer scope", query).data().ranges().get(0).to_ms()).isEqualTo(600000L);
        for (int i = 0; i < 103; i++) {
            db.update("""
                    INSERT INTO chat_message(room_id,user_id,client_message_id,content,created_at)
                    VALUES(4200,1700,?,'same',?)
                    """, "c" + i, i < 101 ? "2026-01-01 10:00:00" :
                    (i == 101 ? "2026-01-01 10:10:00" : "2026-01-01 10:12:00"));
        }
        var page = api.messages("Bearer sync", 5010, 4200, 0, 100).data();
        assertThat(page.items()).hasSize(100);
        assertThat(page.has_more()).isTrue();
        var last = api.messages("Bearer sync", 5010, 4200, Long.parseLong(page.next_after_id()), 100).data();
        assertThat(last.items()).hasSize(1);
        assertThat(last.has_more()).isFalse();
        assertThat(api.messages("Bearer sync", 5020, 4200, 0, 100).data().items()).hasSize(1);
        assertThatThrownBy(() -> api.messages("Bearer scope", 5010, 4200, 0, 100))
                .isInstanceOf(BusinessException.class);
    }
}

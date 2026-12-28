package pl.myproject.kanbanproject2.database;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class SwimlaneBackfillDatabaseTest {

    private final String schema = "sl_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private DriverManagerDataSource dataSource;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        String[] connection = DatabaseTestConfiguration.connection();
        dataSource = new DriverManagerDataSource(connection[0], connection[1], connection[2]);
        dataSource.setSchema(schema);
        jdbc = new JdbcTemplate(dataSource);
    }

    @AfterEach
    void tearDown() {
        new JdbcTemplate(dataSource).execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
    }

    private void migrateTo(String version) {
        Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).createSchemas(true)
                .locations("classpath:db/migration").target(version).load().migrate();
    }

    private int board() {
        return jdbc.queryForObject("insert into boards (name, created_at) values ('Work', now()) returning id", Integer.class);
    }

    private int lane(int board, Integer position) {
        return jdbc.queryForObject("insert into rows (name, position, board_id) values ('Lane', ?, ?) returning id",
                Integer.class, position, board);
    }

    private int card(int board, Integer lane) {
        return jdbc.queryForObject("insert into task (title, completed, position, board_id, row_id) values ('card', false, 7, ?, ?) "
                + "returning id", Integer.class, board, lane);
    }

    private Integer laneOf(int card) {
        return jdbc.queryForObject("select row_id from task where id = ?", Integer.class, card);
    }

    private int version(int card) {
        return jdbc.queryForObject("select version from task where id = ?", Integer.class, card);
    }

    @Test
    @DisplayName("a card without a swimlane goes to the first one of its own board, and every other card stays as it was")
    void leftoversGetTheFirstSwimlane() {
        migrateTo("45");
        int board = board();
        lane(board, null);
        int second = lane(board, 2);
        int first = lane(board, 1);
        lane(board, 1);
        int otherBoard = board();
        int otherFirst = lane(otherBoard, 9);
        int leftover = card(board, null);
        int placed = card(board, second);
        int elsewhere = card(otherBoard, null);
        int withoutLanes = card(board(), null);

        migrateTo("46");

        assertThat(laneOf(leftover)).isEqualTo(first);
        assertThat(version(leftover)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select position from task where id = ?", Integer.class, leftover)).isEqualTo(7);
        assertThat(laneOf(elsewhere)).isEqualTo(otherFirst);
        assertThat(laneOf(placed)).isEqualTo(second);
        assertThat(version(placed)).isZero();
        assertThat(laneOf(withoutLanes)).isNull();
        assertThat(version(withoutLanes)).isZero();
    }
}

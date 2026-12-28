package pl.myproject.kanbanproject2.database;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class WelcomeBodiesDatabaseTest {

    private final String schema = "wb_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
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

    private long device(String name) {
        Integer user = jdbc.queryForObject("insert into users (email, enabled, name, password, locale) "
                + "values (?, true, ?, 'x', 'en') returning id", Integer.class, name + "@example.test", name);
        return jdbc.queryForObject("insert into crypto_devices (user_id, session_chain, signature_key, credential, "
                + "identity_signature, created_at, last_seen_at) values (?, gen_random_uuid(), '1', '1', '1', now(), now()) "
                + "returning id", Long.class, user);
    }

    private long conversation(String groupId) {
        return jdbc.queryForObject("insert into conversations (kind, group_id, epoch, next_seq, needs_commit, "
                + "history_visibility, who_can_add, created_at, last_activity_at) "
                + "values ('GROUP', ?::bytea, 2, 3, false, 'NONE', 'ADMINS', now(), now()) returning id", Long.class, groupId);
    }

    private long welcome(long device, long conversation, long seq, String body) {
        return jdbc.queryForObject("insert into mls_welcomes (device_id, conversation_id, seq, body, created_at) "
                + "values (?, ?, ?, ?::bytea, now()) returning id", Long.class, device, conversation, seq, body);
    }

    @Test
    @DisplayName("welcomes waiting before the migration keep their id and content, stored once per commit")
    void waitingWelcomesSurvive() {
        migrateTo("46");
        long phone = device("phone");
        long laptop = device("laptop");
        long first = conversation("first");
        long second = conversation("second");
        long phoneFirst = welcome(phone, first, 1, "one");
        long laptopFirst = welcome(laptop, first, 1, "one");
        long phoneLater = welcome(phone, first, 2, "two");
        long phoneSecond = welcome(phone, second, 1, "three");

        migrateTo("47");

        List<String> waiting = jdbc.queryForList("select welcome.id || ' ' || welcome.device_id || ' ' "
                + "|| convert_from(shared.body, 'UTF8') from mls_welcomes welcome "
                + "join mls_welcome_bodies shared using (conversation_id, seq) order by welcome.id", String.class);
        assertThat(waiting).containsExactly(phoneFirst + " " + phone + " one", laptopFirst + " " + laptop + " one",
                phoneLater + " " + phone + " two", phoneSecond + " " + phone + " three");
        assertThat(jdbc.queryForObject("select count(*) from mls_welcome_bodies", Integer.class)).isEqualTo(3);
    }
}

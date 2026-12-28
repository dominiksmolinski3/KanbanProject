package pl.myproject.kanbanproject2.database;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@SpringJUnitConfig(DatabaseTestConfiguration.class)
class MigrationsBuildTheMappedSchemaTest {

    private static final Pattern VERSION = Pattern.compile("V(\\d+)__.*\\.sql");

    @Autowired
    private Flyway flyway;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @DisplayName("every migration applies to an empty Postgres, and Hibernate validates every entity against the result")
    void theMigratedSchemaIsTheMappedOne() throws IOException {
        int highest;
        try (Stream<Path> files = Files.list(Path.of("src", "main", "resources", "db", "migration"))) {
            highest = files.map(file -> VERSION.matcher(file.getFileName().toString()))
                    .filter(Matcher::matches)
                    .mapToInt(match -> Integer.parseInt(match.group(1)))
                    .max()
                    .orElseThrow();
        }

        assertThat(flyway.info().current().getVersion().getVersion())
                .as("the context only starts once ddl-auto=validate accepts the migrated schema")
                .isEqualTo(String.valueOf(highest));
        assertThat(jdbc.queryForObject("select current_schema()", String.class))
                .isEqualTo(DatabaseTestConfiguration.SCHEMA);
    }

    @Test
    @DisplayName("every moment the schema stores carries its zone")
    void noTimestampIsZoneless() {
        var zoneless = jdbc.queryForList("""
                select table_name || '.' || column_name from information_schema.columns
                where table_schema = current_schema() and data_type = 'timestamp without time zone'
                  and table_name <> 'flyway_schema_history'
                order by 1""", String.class);
        var zoned = jdbc.queryForObject("""
                select count(*) from information_schema.columns
                where table_schema = current_schema() and data_type = 'timestamp with time zone'""", Integer.class);

        assertThat(zoned).as("the query sees the schema's timestamps at all").isGreaterThan(10);
        assertThat(zoneless).isEmpty();
    }

    @Test
    @DisplayName("no index repeats the first columns of another one on the same table")
    void noIndexIsRedundant() {
        assertThat(redundantIndexes())
                .as("a unique constraint or a longer index already answers these lookups")
                .isEmpty();

        jdbc.execute("create index ix_copy on conversation_members (conversation_id)");
        try {
            assertThat(redundantIndexes()).containsExactly("ix_copy repeats uq_conversation_members");
        } finally {
            jdbc.execute("drop index ix_copy");
        }
    }

    private List<String> redundantIndexes() {
        return jdbc.queryForList("""
                select narrow_name.relname || ' repeats ' || wide_name.relname
                from pg_index narrow
                join pg_class narrow_name on narrow_name.oid = narrow.indexrelid
                join pg_index wide on wide.indrelid = narrow.indrelid and wide.indexrelid <> narrow.indexrelid
                join pg_class wide_name on wide_name.oid = wide.indexrelid
                where narrow_name.relnamespace = current_schema()::regnamespace
                  and not narrow.indisunique
                  and narrow.indpred is null and wide.indpred is null
                  and narrow.indexprs is null and wide.indexprs is null
                  and (narrow.indkey::int2[])[0:narrow.indnatts - 1] = (wide.indkey::int2[])[0:narrow.indnatts - 1]
                  and (narrow.indclass::oid[])[0:narrow.indnatts - 1] = (wide.indclass::oid[])[0:narrow.indnatts - 1]
                order by 1""", String.class);
    }

    @Test
    @DisplayName("every foreign key still has an index leading with it once all migrations have run, dropped indexes included")
    void everyForeignKeyStaysIndexed() {
        assertThat(unindexedForeignKeys()).isEmpty();

        jdbc.execute("create table bare_child (parent_id integer references users (id))");
        try {
            assertThat(unindexedForeignKeys()).containsExactly("bare_child (parent_id)");
        } finally {
            jdbc.execute("drop table bare_child");
        }
    }

    private List<String> unindexedForeignKeys() {
        return jdbc.queryForList("""
                select child.relname || ' (' || referencing.attname || ')'
                from pg_constraint foreign_key
                join pg_class child on child.oid = foreign_key.conrelid
                join pg_attribute referencing
                  on referencing.attrelid = child.oid and referencing.attnum = foreign_key.conkey[1]
                where foreign_key.contype = 'f' and child.relnamespace = current_schema()::regnamespace
                  and not exists (select 1 from pg_index
                                  where indrelid = child.oid and indpred is null and indkey[0] = foreign_key.conkey[1])
                order by 1""", String.class);
    }
}

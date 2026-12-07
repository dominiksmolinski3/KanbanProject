package pl.myproject.kanbanproject2.database;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;
import pl.myproject.kanbanproject2.messaging.Conversation;
import pl.myproject.kanbanproject2.messaging.ConversationKind;
import pl.myproject.kanbanproject2.messaging.ConversationRepository;
import pl.myproject.kanbanproject2.messaging.HistoryVisibility;
import pl.myproject.kanbanproject2.messaging.MessageBlob;
import pl.myproject.kanbanproject2.messaging.MessageBlobRepository;
import pl.myproject.kanbanproject2.messaging.WhoCanAdd;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringJUnitConfig(DatabaseTestConfiguration.class)
class MessageBlobPruneDatabaseTest {

    @Autowired
    private MessageBlobRepository blobs;

    @Autowired
    private ConversationRepository conversations;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private JdbcTemplate jdbc;

    private Conversation conversation() {
        return transactions.execute(status -> conversations.save(new Conversation(ConversationKind.GROUP, null,
                UUID.randomUUID().toString().getBytes(), HistoryVisibility.JOINED, WhoCanAdd.ADMINS, null,
                Instant.now())));
    }

    private void expiredBlob(Conversation conversation, String name) {
        Instant past = Instant.now().minus(1, ChronoUnit.DAYS);
        transactions.executeWithoutResult(status ->
                blobs.save(new MessageBlob(conversation, null, name, 1, past, past)));
    }

    private int remaining(String prefix) {
        return jdbc.queryForObject("select count(*) from message_blobs where blob_name like ?", Integer.class,
                prefix + "%");
    }

    @Test
    @DisplayName("a pruning pass that starts while another holds the expired rows takes none of them, and the rest are taken once")
    void overlappingPassesTakeDifferentRows() throws Exception {
        var prefix = "prune-" + UUID.randomUUID() + "/";
        var group = conversation();
        for (int i = 0; i < 3; i++) {
            expiredBlob(group, prefix + i);
        }
        var holding = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<List<String>> first = pool.submit(() -> transactions.execute(status -> {
                var held = blobs.lockExpired(Instant.now(), 1000).stream().map(MessageBlob::getBlobName).toList();
                holding.countDown();
                try {
                    release.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return held;
            }));
            assertThat(holding.await(30, TimeUnit.SECONDS)).isTrue();

            var other = pool.submit(() -> transactions.execute(status ->
                    blobs.lockExpired(Instant.now(), 1000).stream().map(MessageBlob::getBlobName).toList()))
                    .get(30, TimeUnit.SECONDS);

            assertThat(other).as("rows the first pass holds are skipped, not waited for").doesNotContain(
                    prefix + 0, prefix + 1, prefix + 2);

            release.countDown();
            assertThat(first.get(30, TimeUnit.SECONDS)).contains(prefix + 0, prefix + 1, prefix + 2);
            assertThat(remaining(prefix)).isEqualTo(3);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("a batch is capped at the limit and only expired rows are taken")
    void limitAndExpiry() {
        var prefix = "limit-" + UUID.randomUUID() + "/";
        var group = conversation();
        for (int i = 0; i < 3; i++) {
            expiredBlob(group, prefix + i);
        }
        Instant future = Instant.now().plus(1, ChronoUnit.DAYS);
        transactions.executeWithoutResult(status ->
                blobs.save(new MessageBlob(group, null, prefix + "live", 1, Instant.now(), future)));

        var taken = transactions.execute(status -> blobs.lockExpired(Instant.now(), 2));

        assertThat(taken).hasSize(2).allSatisfy(blob -> assertThat(blob.getBlobName()).doesNotEndWith("live"));
    }
}

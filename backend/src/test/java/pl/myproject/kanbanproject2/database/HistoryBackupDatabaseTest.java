package pl.myproject.kanbanproject2.database;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;
import pl.myproject.kanbanproject2.messaging.HistoryBackup;
import pl.myproject.kanbanproject2.messaging.HistoryBackupRepository;
import pl.myproject.kanbanproject2.user.User;
import pl.myproject.kanbanproject2.user.UserRepository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringJUnitConfig(DatabaseTestConfiguration.class)
class HistoryBackupDatabaseTest {

    @Autowired
    private HistoryBackupRepository backups;

    @Autowired
    private UserRepository users;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private JdbcTemplate jdbc;

    private User account() {
        return transactions.execute(status -> {
            var user = new User("backup", "backup-" + UUID.randomUUID() + "@example.test", "hashed");
            user.setEnabled(true);
            return users.save(user);
        });
    }

    private void backup(User owner, String blobName) {
        transactions.executeWithoutResult(status ->
                backups.saveAndFlush(new HistoryBackup(owner.getId(), blobName, 10, Instant.now())));
    }

    @Test
    @DisplayName("a replaced backup moves to the next version and points at the new blob")
    void replacing() {
        var owner = account();
        var first = "history-backups/" + owner.getId() + "/" + UUID.randomUUID();
        var second = "history-backups/" + owner.getId() + "/" + UUID.randomUUID();
        backup(owner, first);

        transactions.executeWithoutResult(status ->
                backups.lockByUserId(owner.getId()).orElseThrow().replace(second, 20, Instant.now()));

        var stored = backups.findById(owner.getId()).orElseThrow();
        assertThat(stored.getVersion()).isEqualTo(2);
        assertThat(stored.getBlobName()).isEqualTo(second);
        assertThat(stored.getSizeBytes()).isEqualTo(20);
    }

    @Test
    @DisplayName("the orphan sweep sees only blob names a backup still points at")
    void referencedBlobs() {
        var owner = account();
        var kept = "history-backups/" + owner.getId() + "/" + UUID.randomUUID();
        var orphan = "history-backups/" + owner.getId() + "/" + UUID.randomUUID();
        backup(owner, kept);

        assertThat(backups.findBlobNamesIn(List.of(kept, orphan))).containsExactly(kept);
    }

    @Test
    @DisplayName("deleting the account deletes its backup row")
    void accountDeletionCascades() {
        var owner = account();
        backup(owner, "history-backups/" + owner.getId() + "/" + UUID.randomUUID());

        jdbc.update("delete from users where id = ?", owner.getId());

        assertThat(backups.findById(owner.getId())).isEmpty();
    }
}

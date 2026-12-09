package pl.myproject.kanbanproject2.messaging;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;
import pl.myproject.kanbanproject2.database.DatabaseTestConfiguration;
import pl.myproject.kanbanproject2.user.User;
import pl.myproject.kanbanproject2.user.UserRepository;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

@SpringJUnitConfig(DatabaseTestConfiguration.class)
class KeyLogTreeDatabaseTest {

    @Autowired
    private UserRepository users;
    @Autowired
    private KeyLogRepository keyLog;
    @Autowired
    private LogLeafRepository leaves;
    @Autowired
    private LogHeadRepository heads;
    @Autowired
    private LogSigningKeyRepository keys;
    @Autowired
    private TransactionTemplate transactions;
    @Autowired
    private JdbcTemplate jdbc;

    private LogPublisher publisher() {
        MessagingProperties properties = new MessagingProperties(true, "", "a database test log secret");
        KeyLogTree tree = new KeyLogTree(leaves);
        return new LogPublisher(properties, keyLog, leaves, heads, keys, tree, new LogSigner(properties),
                transactions, Clock.systemUTC());
    }

    private User account() {
        return transactions.execute(status -> {
            User user = new User("log", "log-" + UUID.randomUUID() + "@example.test", "hashed");
            user.setEnabled(true);
            return users.save(user);
        });
    }

    private List<byte[]> append(User user, int count) {
        List<byte[]> hashes = new ArrayList<>();
        transactions.executeWithoutResult(status -> {
            byte[] prev = keyLog.findFirstByUserOrderByIdDesc(user).map(KeyLogEntry::getEntryHash).orElse(null);
            for (int i = 0; i < count; i++) {
                byte[] subject = UUID.randomUUID().toString().getBytes();
                byte[] hash = KeyDirectory.entryHash(prev, KeyChange.DEVICE_ADDED, subject);
                keyLog.save(new KeyLogEntry(user, KeyChange.DEVICE_ADDED, subject, prev, hash, Instant.now()));
                hashes.add(hash);
                prev = hash;
            }
        });
        return hashes;
    }

    private long size() {
        return jdbc.queryForObject("SELECT tree_size FROM log_state", Long.class);
    }

    @Test
    @DisplayName("entries are sequenced into contiguous leaves whose hash matches the Java formula, and sequencing is idempotent")
    void sequencing() {
        User user = account();
        List<byte[]> hashes = append(user, 3);
        LogPublisher publisher = publisher();
        long before = size();

        while (publisher.sequence() > 0) {
            // drain everything pending, including entries other tests left behind
        }

        assertThat(size()).isGreaterThanOrEqualTo(before + 3);
        assertThat(publisher.sequence()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM log_leaves", Long.class)).isEqualTo(size());
        assertThat(jdbc.queryForObject("SELECT max(leaf_index) + 1 FROM log_leaves", Long.class)).isEqualTo(size());
        List<Long> indexes = jdbc.queryForList(
                "SELECT leaf_index FROM key_log WHERE user_id = ? ORDER BY id", Long.class, user.getId());
        assertThat(indexes).hasSize(3).doesNotContainNull().isSorted();
        for (int i = 0; i < 3; i++) {
            byte[] stored = jdbc.queryForObject("SELECT leaf_hash FROM log_leaves WHERE leaf_index = ?",
                    byte[].class, indexes.get(i));
            assertThat(stored).isEqualTo(LogLeaf.hashOf(user.getId(), hashes.get(i)));
        }
    }

    @Test
    @DisplayName("two sequencers running together never give two entries the same leaf")
    void concurrentSequencers() throws Exception {
        List<User> accounts = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            User user = account();
            accounts.add(user);
            append(user, 5);
        }
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Integer>> runs = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                Callable<Integer> run = () -> {
                    int total = 0;
                    int added;
                    LogPublisher publisher = publisher();
                    while ((added = publisher.sequence()) > 0) {
                        total += added;
                    }
                    return total;
                };
                runs.add(pool.submit(run));
            }
            for (Future<Integer> run : runs) {
                run.get();
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(jdbc.queryForObject("SELECT count(*) FROM key_log WHERE leaf_index IS NULL", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(DISTINCT leaf_index) FROM key_log", Long.class))
                .isEqualTo(jdbc.queryForObject("SELECT count(*) FROM key_log", Long.class));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM log_leaves", Long.class)).isEqualTo(size());
    }

    @Test
    @DisplayName("deleting an account leaves its leaves and the signed root unchanged")
    void accountDeletion() {
        User user = account();
        append(user, 2);
        LogPublisher publisher = publisher();
        while (publisher.sequence() > 0) {
            // drain
        }
        long size = size();
        KeyLogTree tree = new KeyLogTree(leaves);
        byte[] root = tree.root(size);

        transactions.executeWithoutResult(status -> users.deleteById(user.getId()));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM key_log WHERE user_id = ?", Long.class, user.getId())).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM log_leaves", Long.class)).isEqualTo(size);
        assertThat(new KeyLogTree(leaves).root(size)).isEqualTo(root);
    }

    @Test
    @DisplayName("a signed head verifies, and a later head is proven to extend it")
    void headsAndConsistency() {
        User user = account();
        append(user, 2);
        LogPublisher publisher = publisher();
        while (publisher.sequence() > 0) {
            // drain
        }
        assertThat(publisher.signHead()).isTrue();
        LogHead first = heads.findFirstByOrderByTreeSizeDesc().orElseThrow();
        assertThat(publisher.signHead()).isFalse();

        append(user, 3);
        while (publisher.sequence() > 0) {
            // drain
        }
        assertThat(publisher.signHead()).isTrue();
        LogHead second = heads.findFirstByOrderByTreeSizeDesc().orElseThrow();
        assertThat(second.getTreeSize()).isEqualTo(first.getTreeSize() + 3);

        KeyLogTree tree = new KeyLogTree(leaves);
        List<byte[]> proof = tree.consistencyProof(first.getTreeSize(), second.getTreeSize());
        assertThat(MerkleTree.verifyConsistency(first.getTreeSize(), second.getTreeSize(), proof,
                first.getRootHash(), second.getRootHash())).isTrue();
        LogSigner signer = new LogSigner(new MessagingProperties(true, "", "a database test log secret"));
        byte[] message = LogSigner.headBytes(second.getTreeSize(), second.getRootHash(), second.getSignedAt());
        assertThat(IdentitySignatures.verify(signer.publicKey(), second.getSignature(), LogSigner.HEAD_ED25519, message)).isTrue();
        assertThat(IdentitySignatures.verifyMlDsa(signer.publicKeyMlDsa(), second.getSignatureMlDsa(),
                LogSigner.HEAD_ML_DSA, message)).isTrue();
    }
}

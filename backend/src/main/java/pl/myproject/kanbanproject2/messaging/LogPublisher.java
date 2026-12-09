package pl.myproject.kanbanproject2.messaging;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Slf4j
@Component
public class LogPublisher {

    static final int BATCH = 500;

    private final MessagingProperties properties;
    private final KeyLogRepository keyLog;
    private final LogLeafRepository leaves;
    private final LogHeadRepository heads;
    private final LogSigningKeyRepository keys;
    private final KeyLogTree tree;
    private final LogSigner signer;
    private final TransactionOperations transactions;
    private final Clock clock;

    @Autowired
    public LogPublisher(MessagingProperties properties, KeyLogRepository keyLog, LogLeafRepository leaves,
                        LogHeadRepository heads, LogSigningKeyRepository keys, KeyLogTree tree, LogSigner signer,
                        TransactionOperations transactions) {
        this(properties, keyLog, leaves, heads, keys, tree, signer, transactions, Clock.systemUTC());
    }

    LogPublisher(MessagingProperties properties, KeyLogRepository keyLog, LogLeafRepository leaves,
                 LogHeadRepository heads, LogSigningKeyRepository keys, KeyLogTree tree, LogSigner signer,
                 TransactionOperations transactions, Clock clock) {
        this.properties = properties;
        this.keyLog = keyLog;
        this.leaves = leaves;
        this.heads = heads;
        this.keys = keys;
        this.tree = tree;
        this.signer = signer;
        this.transactions = transactions;
        this.clock = clock;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 30_000)
    public void publish() {
        if (!properties.enabled()) {
            return;
        }
        try {
            int added;
            do {
                added = sequence();
            } while (added == BATCH);
            signHead();
        } catch (RuntimeException e) {
            log.warn("Could not publish the key log: {}", e.getMessage());
        }
    }

    int sequence() {
        Integer added = transactions.execute(status -> {
            long size = leaves.lockSize();
            List<KeyLogEntry> pending = keyLog.findUnsequenced(PageRequest.of(0, BATCH));
            for (KeyLogEntry entry : pending) {
                entry.assignLeaf(size);
                leaves.save(new LogLeaf(size, LogLeaf.hashOf(entry.getUser().getId(), entry.getEntryHash())));
                size++;
            }
            if (!pending.isEmpty()) {
                leaves.setSize(size);
            }
            return pending.size();
        });
        return added == null ? 0 : added;
    }

    boolean signHead() {
        if (!signer.isConfigured()) {
            return false;
        }
        Boolean signed = transactions.execute(status -> {
            long size = leaves.size();
            boolean current = heads.findFirstByOrderByTreeSizeDesc()
                    .map(head -> head.getTreeSize() >= size)
                    .orElse(false);
            if (size == 0 || current) {
                return false;
            }
            Instant at = clock.instant().truncatedTo(ChronoUnit.MILLIS);
            byte[] root = tree.root(size);
            LogSigner.HeadSignatures signatures = signer.sign(size, root, at);
            keys.insertIfAbsent(signer.keyId(), signer.publicKey(), signer.publicKeyMlDsa(), at);
            heads.insertIfAbsent(size, root, at, signer.keyId(), signatures.signature(), signatures.signatureMlDsa());
            return true;
        });
        return Boolean.TRUE.equals(signed);
    }
}

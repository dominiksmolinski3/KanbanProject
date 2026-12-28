package pl.myproject.kanbanproject2.messaging;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.util.List;

@Slf4j
@Component
public class MessageBlobPrune {

    static final int BATCH = 200;

    private final MessageBlobRepository blobs;
    private final MessageBlobService service;
    private final TransactionOperations transactions;
    private final Clock clock;

    @Autowired
    public MessageBlobPrune(MessageBlobRepository blobs, MessageBlobService service,
                            TransactionOperations transactions) {
        this(blobs, service, transactions, Clock.systemUTC());
    }

    MessageBlobPrune(MessageBlobRepository blobs, MessageBlobService service, TransactionOperations transactions,
                     Clock clock) {
        this.blobs = blobs;
        this.service = service;
        this.transactions = transactions;
        this.clock = clock;
    }

    @Scheduled(cron = "0 50 4 * * *")
    public void prune() {
        int removed = 0;
        List<String> batch = deleteExpiredRows();
        while (!batch.isEmpty()) {
            batch.forEach(service::removeQuietly);
            removed += batch.size();
            batch = deleteExpiredRows();
        }
        if (removed > 0) {
            log.info("Pruned {} expired message attachment(s)", removed);
        }
    }

    private List<String> deleteExpiredRows() {
        return transactions.execute(status -> {
            List<MessageBlob> expired = blobs.lockExpired(clock.instant(), BATCH);
            blobs.deleteAll(expired);
            return expired.stream().map(MessageBlob::getBlobName).toList();
        });
    }
}

package pl.myproject.kanbanproject2.storage;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Slf4j
@Component
public class BlobRemoval {

    private final BlobStore blobStore;
    private final Executor background;

    @Autowired
    public BlobRemoval(BlobStore blobStore) {
        this(blobStore, new ThreadPoolExecutor(0, 1, 1, TimeUnit.MINUTES, new LinkedBlockingQueue<>(),
                Thread.ofPlatform().daemon().name("blob-removal").factory()));
    }

    public BlobRemoval(BlobStore blobStore, Executor background) {
        this.blobStore = blobStore;
        this.background = background;
    }

    public void now(String blobName) {
        try {
            blobStore.remove(blobName);
        } catch (RuntimeException e) {
            log.warn("Left an orphaned blob behind: {} ({})", blobName, e.getMessage());
        }
    }

    public void afterCommit(List<String> blobNames) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            inBackground(blobNames);
            return;
        }
        // Spring releases the connection only after these callbacks, so removing here would hold it for the store.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) {
                    inBackground(blobNames);
                }
            }
        });
    }

    private void inBackground(List<String> blobNames) {
        background.execute(() -> blobNames.forEach(this::now));
    }
}

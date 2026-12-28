package pl.myproject.kanbanproject2.storage;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class BlobRemovalTest {

    private static final TransactionTemplate TRANSACTIONS = new TransactionTemplate(
            new AbstractPlatformTransactionManager() {
                @Override
                protected Object doGetTransaction() {
                    return new Object();
                }

                @Override
                protected void doBegin(Object transaction, TransactionDefinition definition) {
                }

                @Override
                protected void doCommit(DefaultTransactionStatus status) {
                }

                @Override
                protected void doRollback(DefaultTransactionStatus status) {
                }
            });

    private final BlobStore store = mock(BlobStore.class);
    private final BlobRemoval removal = new BlobRemoval(store, Runnable::run);

    @Test
    @DisplayName("blobs go once the transaction has committed, not before")
    void afterTheCommit() {
        TRANSACTIONS.executeWithoutResult(status -> {
            removal.afterCommit(List.of("tasks/1/a", "tasks/1/b"));
            verify(store, never()).remove(anyString());
        });

        verify(store).remove("tasks/1/a");
        verify(store).remove("tasks/1/b");
    }

    @Test
    @DisplayName("a rollback keeps the blobs, because their rows are still there")
    void notAfterARollback() {
        TRANSACTIONS.executeWithoutResult(status -> {
            removal.afterCommit(List.of("tasks/1/a"));
            status.setRollbackOnly();
        });

        verify(store, never()).remove(anyString());
    }

    @Test
    @DisplayName("one blob the store will not delete does not keep the others")
    void oneFailureIsNotAll() {
        doThrow(new BlobStoreException("busy", new IllegalStateException())).when(store).remove("tasks/1/a");

        removal.afterCommit(List.of("tasks/1/a", "tasks/1/b"));

        verify(store).remove("tasks/1/b");
    }
}

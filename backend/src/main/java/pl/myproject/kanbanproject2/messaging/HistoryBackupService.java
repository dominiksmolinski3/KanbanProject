package pl.myproject.kanbanproject2.messaging;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.multipart.MultipartFile;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.storage.BlobStore;
import pl.myproject.kanbanproject2.storage.BlobStoreException;
import pl.myproject.kanbanproject2.user.User;

import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
public class HistoryBackupService {

    static final String BLOB_PREFIX = "history-backups/";

    public static final long MAX_BACKUP_BYTES = 10L * 1024 * 1024;

    private final ConversationAccess access;
    private final IdentityKeyRepository identities;
    private final HistoryBackupRepository backups;
    private final BlobStore blobStore;
    private final TransactionOperations transactions;
    private final Clock clock;

    @Autowired
    public HistoryBackupService(ConversationAccess access, IdentityKeyRepository identities,
                                HistoryBackupRepository backups, BlobStore blobStore,
                                TransactionOperations transactions) {
        this(access, identities, backups, blobStore, transactions, Clock.systemUTC());
    }

    HistoryBackupService(ConversationAccess access, IdentityKeyRepository identities, HistoryBackupRepository backups,
                         BlobStore blobStore, TransactionOperations transactions, Clock clock) {
        this.access = access;
        this.identities = identities;
        this.backups = backups;
        this.blobStore = blobStore;
        this.transactions = transactions;
        this.clock = clock;
    }

    public HistoryBackupDto store(User caller, int expectedVersion, MultipartFile file) {
        String blobName = transactions.execute(status -> {
            requireUsable(caller);
            validate(file);
            requireVersion(backups.findById(caller.getId()), expectedVersion);
            return BLOB_PREFIX + caller.getId() + "/" + UUID.randomUUID();
        });
        try (InputStream data = file.getInputStream()) {
            blobStore.put(blobName, "application/octet-stream", data, file.getSize());
        } catch (IOException | BlobStoreException e) {
            throw new GlobalException(ExceptionIdentifier.FILE_UPLOAD_FAILED, e);
        }
        Replaced replaced;
        try {
            replaced = transactions.execute(status -> {
                Optional<HistoryBackup> current = backups.lockByUserId(caller.getId());
                requireVersion(current, expectedVersion);
                if (current.isEmpty()) {
                    HistoryBackup created = backups.saveAndFlush(
                            new HistoryBackup(caller.getId(), blobName, file.getSize(), clock.instant()));
                    return new Replaced(HistoryBackupDto.of(created), null);
                }
                HistoryBackup backup = current.get();
                String previous = backup.getBlobName();
                backup.replace(blobName, file.getSize(), clock.instant());
                return new Replaced(HistoryBackupDto.of(backups.saveAndFlush(backup)), previous);
            });
        } catch (RuntimeException e) {
            removeQuietly(blobName);
            throw e;
        }
        if (replaced.previousBlob() != null) {
            removeQuietly(replaced.previousBlob());
        }
        return replaced.backup();
    }

    public HistoryBackupContent content(User caller) {
        HistoryBackup backup = transactions.execute(status -> {
            access.requireEnabled();
            return backups.findById(caller.getId()).orElseThrow(HistoryBackupService::notFound);
        });
        try {
            return new HistoryBackupContent(blobStore.read(backup.getBlobName()), backup.getSizeBytes(),
                    backup.getVersion());
        } catch (BlobStoreException e) {
            throw new GlobalException(ExceptionIdentifier.FILE_UPLOAD_FAILED, e);
        }
    }

    public void delete(User caller) {
        String blobName = transactions.execute(status -> {
            access.requireEnabled();
            Optional<HistoryBackup> backup = backups.lockByUserId(caller.getId());
            backup.ifPresent(backups::delete);
            return backup.map(HistoryBackup::getBlobName).orElse(null);
        });
        if (blobName != null) {
            removeQuietly(blobName);
            log.info("Deleted the message history backup of user {}", caller.getId());
        }
    }

    private void requireUsable(User caller) {
        access.requireEnabled();
        if (!identities.existsById(caller.getId())) {
            throw new GlobalException(ExceptionIdentifier.IDENTITY_KEY_NOT_FOUND,
                    "Set up encrypted messages before backing up their history");
        }
        if (!blobStore.isConfigured()) {
            throw new GlobalException(ExceptionIdentifier.ATTACHMENT_STORAGE_UNAVAILABLE,
                    "File storage is not configured, so the history backup cannot be stored");
        }
    }

    private static void requireVersion(Optional<HistoryBackup> current, int expectedVersion) {
        int version = current.map(HistoryBackup::getVersion).orElse(0);
        if (version != expectedVersion) {
            throw new GlobalException(ExceptionIdentifier.HISTORY_BACKUP_CONFLICT,
                    "The history backup is at version " + version + ", not " + expectedVersion);
        }
    }

    private static void validate(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new GlobalException(ExceptionIdentifier.INVALID_ATTACHMENT, "The backup cannot be empty");
        }
        if (file.getSize() > MAX_BACKUP_BYTES) {
            throw new GlobalException(ExceptionIdentifier.HISTORY_BACKUP_TOO_LARGE);
        }
    }

    private void removeQuietly(String blobName) {
        try {
            blobStore.remove(blobName);
        } catch (BlobStoreException e) {
            log.warn("Could not remove history backup blob {}: {}", blobName, e.getMessage());
        }
    }

    private static GlobalException notFound() {
        return new GlobalException(ExceptionIdentifier.HISTORY_BACKUP_NOT_FOUND);
    }

    private record Replaced(HistoryBackupDto backup, String previousBlob) {
    }
}

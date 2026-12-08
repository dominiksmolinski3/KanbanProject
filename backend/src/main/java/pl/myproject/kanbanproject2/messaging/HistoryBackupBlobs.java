package pl.myproject.kanbanproject2.messaging;

import org.springframework.stereotype.Component;
import pl.myproject.kanbanproject2.storage.BlobOwner;

import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

@Component
class HistoryBackupBlobs implements BlobOwner {

    private final HistoryBackupRepository backups;

    HistoryBackupBlobs(HistoryBackupRepository backups) {
        this.backups = backups;
    }

    @Override
    public String prefix() {
        return HistoryBackupService.BLOB_PREFIX;
    }

    @Override
    public Set<String> referenced(Collection<String> blobNames) {
        return new HashSet<>(backups.findBlobNamesIn(blobNames));
    }
}

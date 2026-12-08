package pl.myproject.kanbanproject2.messaging;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface HistoryBackupRepository extends JpaRepository<HistoryBackup, Integer> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT backup FROM HistoryBackup backup WHERE backup.userId = :userId")
    Optional<HistoryBackup> lockByUserId(Integer userId);

    @Query("SELECT backup.blobName FROM HistoryBackup backup WHERE backup.blobName IN :blobNames")
    List<String> findBlobNamesIn(Collection<String> blobNames);
}

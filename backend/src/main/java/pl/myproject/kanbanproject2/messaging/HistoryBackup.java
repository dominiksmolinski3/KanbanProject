package pl.myproject.kanbanproject2.messaging;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "history_backups")
public class HistoryBackup {

    @Id
    @Column(name = "user_id")
    private Integer userId;

    @Column(name = "version", nullable = false)
    private int version;

    @Column(name = "blob_name", nullable = false, unique = true)
    private String blobName;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected HistoryBackup() {
    }

    public HistoryBackup(Integer userId, String blobName, long sizeBytes, Instant updatedAt) {
        this.userId = userId;
        this.version = 1;
        this.blobName = blobName;
        this.sizeBytes = sizeBytes;
        this.updatedAt = updatedAt;
    }

    public void replace(String blobName, long sizeBytes, Instant updatedAt) {
        this.version++;
        this.blobName = blobName;
        this.sizeBytes = sizeBytes;
        this.updatedAt = updatedAt;
    }

    public Integer getUserId() {
        return userId;
    }

    public int getVersion() {
        return version;
    }

    public String getBlobName() {
        return blobName;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

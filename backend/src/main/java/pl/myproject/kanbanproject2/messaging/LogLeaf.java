package pl.myproject.kanbanproject2.messaging;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

@Entity
@Table(name = "log_leaves")
public class LogLeaf {

    static final byte[] LEAF_LABEL = "KanbanProject key log leaf v1".getBytes(StandardCharsets.US_ASCII);

    @Id
    @Column(name = "leaf_index")
    private Long leafIndex;

    @Column(name = "leaf_hash", nullable = false)
    private byte[] leafHash;

    protected LogLeaf() {
    }

    public LogLeaf(long leafIndex, byte[] leafHash) {
        this.leafIndex = leafIndex;
        this.leafHash = leafHash.clone();
    }

    public Long getLeafIndex() {
        return leafIndex;
    }

    public byte[] getLeafHash() {
        return leafHash.clone();
    }

    static byte[] hashOf(Integer userId, byte[] entryHash) {
        byte[] data = ByteBuffer.allocate(LEAF_LABEL.length + Integer.BYTES + entryHash.length)
                .put(LEAF_LABEL)
                .putInt(userId)
                .put(entryHash)
                .array();
        return MerkleTree.leafHash(data);
    }
}

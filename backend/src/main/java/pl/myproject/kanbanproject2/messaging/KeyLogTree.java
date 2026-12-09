package pl.myproject.kanbanproject2.messaging;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
public class KeyLogTree {

    private final LogLeafRepository leaves;
    private final List<byte[]> cache = new ArrayList<>();
    private final MerkleTree tree = new MerkleTree(index -> cache.get(Math.toIntExact(index)));

    public KeyLogTree(LogLeafRepository leaves) {
        this.leaves = leaves;
    }

    synchronized byte[] root(long size) {
        load(size);
        return tree.root(size);
    }

    synchronized List<byte[]> inclusionProof(long index, long size) {
        load(size);
        return tree.inclusionProof(index, size);
    }

    synchronized List<byte[]> consistencyProof(long from, long to) {
        load(to);
        return tree.consistencyProof(from, to);
    }

    private void load(long size) {
        if (cache.size() >= size) {
            return;
        }
        List<byte[]> more = leaves.hashesBetween(cache.size(), size);
        if (cache.size() + more.size() < size) {
            throw new IllegalStateException("The key log is missing leaves below " + size);
        }
        cache.addAll(more);
    }
}

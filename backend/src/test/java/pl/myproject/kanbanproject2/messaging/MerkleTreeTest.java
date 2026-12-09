package pl.myproject.kanbanproject2.messaging;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MerkleTreeTest {

    private static byte[] leaf(long index) {
        return MerkleTree.leafHash(("leaf " + index).getBytes(StandardCharsets.US_ASCII));
    }

    private static MerkleTree tree() {
        return new MerkleTree(MerkleTreeTest::leaf);
    }

    private static byte[] naiveRoot(long start, long size) {
        if (size == 1) {
            return leaf(start);
        }
        long split = Long.highestOneBit(size - 1);
        return MerkleTree.inner(naiveRoot(start, split), naiveRoot(start + split, size - split));
    }

    @Test
    @DisplayName("the root of one leaf is the leaf hash, and of two is their inner hash")
    void smallTrees() {
        assertThat(tree().root(1)).isEqualTo(leaf(0));
        assertThat(tree().root(2)).isEqualTo(MerkleTree.inner(leaf(0), leaf(1)));
        assertThat(tree().root(3)).isEqualTo(MerkleTree.inner(MerkleTree.inner(leaf(0), leaf(1)), leaf(2)));
    }

    @Test
    @DisplayName("the memoised root equals a plain recursive computation at every size")
    void rootsMatchTheDefinition() {
        MerkleTree tree = tree();
        for (long size = 1; size <= 70; size++) {
            assertThat(tree.root(size)).as("size %d", size).isEqualTo(naiveRoot(0, size));
        }
    }

    @Test
    @DisplayName("every leaf of every tree up to 70 leaves has an inclusion proof that verifies, and only for that leaf")
    void inclusionProofs() {
        MerkleTree tree = tree();
        for (long size = 1; size <= 70; size++) {
            byte[] root = tree.root(size);
            for (long index = 0; index < size; index++) {
                List<byte[]> proof = tree.inclusionProof(index, size);
                assertThat(MerkleTree.verifyInclusion(leaf(index), index, size, proof, root))
                        .as("leaf %d of %d", index, size).isTrue();
                long other = (index + 1) % size;
                if (other != index) {
                    assertThat(MerkleTree.verifyInclusion(leaf(other), index, size, proof, root)).isFalse();
                }
            }
        }
    }

    @Test
    @DisplayName("every pair of sizes up to 70 has a consistency proof that verifies against both roots")
    void consistencyProofs() {
        MerkleTree tree = tree();
        for (long to = 1; to <= 70; to++) {
            for (long from = 1; from <= to; from++) {
                List<byte[]> proof = tree.consistencyProof(from, to);
                assertThat(MerkleTree.verifyConsistency(from, to, proof, tree.root(from), tree.root(to)))
                        .as("%d to %d", from, to).isTrue();
            }
        }
    }

    @Test
    @DisplayName("a proof fails against a rewritten history, a wrong size or a damaged path")
    void tamperedProofsFail() {
        MerkleTree tree = tree();
        List<byte[]> proof = tree.consistencyProof(5, 12);
        byte[] rewrittenOldRoot = new MerkleTree(index -> index == 2 ? leaf(99) : leaf(index)).root(5);

        assertThat(MerkleTree.verifyConsistency(5, 12, proof, rewrittenOldRoot, tree.root(12))).isFalse();
        assertThat(MerkleTree.verifyConsistency(5, 12, proof, tree.root(5), tree.root(11))).isFalse();
        assertThat(MerkleTree.verifyConsistency(5, 12, proof.subList(1, proof.size()), tree.root(5), tree.root(12)))
                .isFalse();
        assertThat(MerkleTree.verifyConsistency(5, 12, List.of(), tree.root(5), tree.root(12))).isFalse();
        assertThat(MerkleTree.verifyConsistency(0, 12, proof, tree.root(5), tree.root(12))).isFalse();
        assertThat(MerkleTree.verifyConsistency(12, 5, proof, tree.root(5), tree.root(12))).isFalse();
        assertThat(MerkleTree.verifyConsistency(5, 5, List.of(leaf(1)), tree.root(5), tree.root(5))).isFalse();
        assertThat(MerkleTree.verifyConsistency(5, 5, List.of(), tree.root(5), tree.root(5))).isTrue();

        List<byte[]> inclusion = tree.inclusionProof(3, 12);
        assertThat(MerkleTree.verifyInclusion(leaf(3), 12, 12, inclusion, tree.root(12))).isFalse();
        assertThat(MerkleTree.verifyInclusion(leaf(3), -1, 12, inclusion, tree.root(12))).isFalse();
        List<byte[]> longer = new ArrayList<>(inclusion);
        longer.add(leaf(0));
        assertThat(MerkleTree.verifyInclusion(leaf(3), 3, 12, longer, tree.root(12))).isFalse();
        assertThat(MerkleTree.verifyInclusion(leaf(3), 3, 12, inclusion.subList(0, 2), tree.root(12))).isFalse();
    }

    @Test
    @DisplayName("an empty tree, a missing leaf and an impossible range are refused")
    void refusals() {
        MerkleTree tree = tree();
        assertThatThrownBy(() -> tree.root(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tree.inclusionProof(4, 4)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tree.inclusionProof(-1, 4)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tree.consistencyProof(0, 4)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> tree.consistencyProof(5, 4)).isInstanceOf(IllegalArgumentException.class);
    }
}

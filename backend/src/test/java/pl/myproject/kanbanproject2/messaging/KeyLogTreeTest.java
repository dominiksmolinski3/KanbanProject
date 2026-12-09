package pl.myproject.kanbanproject2.messaging;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KeyLogTreeTest {

    private static byte[] leaf(long index) {
        return MerkleTree.leafHash(("leaf " + index).getBytes(StandardCharsets.US_ASCII));
    }

    private static List<byte[]> leaves(long from, long to) {
        List<byte[]> hashes = new ArrayList<>();
        for (long index = from; index < to; index++) {
            hashes.add(leaf(index));
        }
        return hashes;
    }

    @Test
    @DisplayName("leaves are read once and only the missing ones are asked for as the tree grows")
    void loadsWhatIsMissing() {
        LogLeafRepository repository = mock(LogLeafRepository.class);
        when(repository.hashesBetween(0, 4)).thenReturn(leaves(0, 4));
        when(repository.hashesBetween(4, 6)).thenReturn(leaves(4, 6));
        KeyLogTree tree = new KeyLogTree(repository);

        byte[] root = tree.root(4);
        tree.inclusionProof(1, 4);
        tree.consistencyProof(2, 6);

        assertThat(root).isEqualTo(new MerkleTree(KeyLogTreeTest::leaf).root(4));
        verify(repository, times(1)).hashesBetween(0, 4);
        verify(repository, times(1)).hashesBetween(4, 6);
        verify(repository, never()).hashesBetween(0, 6);
    }

    @Test
    @DisplayName("a gap in the stored leaves is an error, not a wrong root")
    void missingLeaves() {
        LogLeafRepository repository = mock(LogLeafRepository.class);
        when(repository.hashesBetween(anyLong(), anyLong())).thenReturn(leaves(0, 2));

        assertThatThrownBy(() -> new KeyLogTree(repository).root(4)).isInstanceOf(IllegalStateException.class);
    }
}

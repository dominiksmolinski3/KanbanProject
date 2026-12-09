package pl.myproject.kanbanproject2.messaging;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.support.TransactionOperations;
import pl.myproject.kanbanproject2.user.User;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LogPublisherTest {

    private static final Instant NOW = Instant.parse("2026-12-09T10:00:00.123456Z");

    private KeyLogRepository keyLog;
    private LogLeafRepository leaves;
    private LogHeadRepository heads;
    private LogSigningKeyRepository keys;
    private KeyLogTree tree;
    private LogSigner signer;

    private static KeyLogEntry entry(int userId, int seed) {
        User user = new User("someone", "someone" + userId + "@example.test", "hashed");
        user.setId(userId);
        byte[] hash = new byte[32];
        hash[0] = (byte) seed;
        return new KeyLogEntry(user, KeyChange.DEVICE_ADDED, new byte[]{1}, null, hash, NOW);
    }

    private LogPublisher publisher(MessagingProperties properties) {
        return new LogPublisher(properties, keyLog, leaves, heads, keys, tree, signer,
                TransactionOperations.withoutTransaction(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private LogPublisher publisher() {
        return publisher(new MessagingProperties(true, "", "a log secret"));
    }

    @BeforeEach
    void setUp() {
        keyLog = mock(KeyLogRepository.class);
        leaves = mock(LogLeafRepository.class);
        heads = mock(LogHeadRepository.class);
        keys = mock(LogSigningKeyRepository.class);
        tree = mock(KeyLogTree.class);
        signer = new LogSigner(new MessagingProperties(true, "", "a log secret"));
        when(heads.findFirstByOrderByTreeSizeDesc()).thenReturn(Optional.empty());
    }

    @Test
    @DisplayName("new entries get the next leaf indexes in order and the tree size moves past them")
    void sequencing() {
        KeyLogEntry first = entry(4, 1);
        KeyLogEntry second = entry(5, 2);
        when(leaves.lockSize()).thenReturn(10L);
        when(keyLog.findUnsequenced(any(Pageable.class))).thenReturn(List.of(first, second));

        assertThat(publisher().sequence()).isEqualTo(2);

        assertThat(first.getLeafIndex()).isEqualTo(10);
        assertThat(second.getLeafIndex()).isEqualTo(11);
        ArgumentCaptor<LogLeaf> saved = ArgumentCaptor.forClass(LogLeaf.class);
        verify(leaves, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(LogLeaf::getLeafIndex).containsExactly(10L, 11L);
        assertThat(saved.getAllValues().get(0).getLeafHash()).isEqualTo(LogLeaf.hashOf(4, first.getEntryHash()));
        verify(leaves).setSize(12);
    }

    @Test
    @DisplayName("with nothing new the tree size is left alone")
    void nothingToSequence() {
        when(leaves.lockSize()).thenReturn(10L);
        when(keyLog.findUnsequenced(any(Pageable.class))).thenReturn(List.of());

        assertThat(publisher().sequence()).isZero();

        verify(leaves, never()).setSize(anyLong());
        verify(leaves, never()).save(any());
    }

    @Test
    @DisplayName("a head is signed for the current size and stored with the key that signed it")
    void signsAHead() {
        byte[] root = new byte[32];
        root[5] = 7;
        when(leaves.size()).thenReturn(12L);
        when(tree.root(12)).thenReturn(root);

        assertThat(publisher().signHead()).isTrue();

        ArgumentCaptor<byte[]> signature = ArgumentCaptor.forClass(byte[].class);
        ArgumentCaptor<byte[]> signatureMlDsa = ArgumentCaptor.forClass(byte[].class);
        Instant at = Instant.parse("2026-12-09T10:00:00.123Z");
        verify(heads).insertIfAbsent(eq(12L), eq(root), eq(at), eq(signer.keyId()), signature.capture(),
                signatureMlDsa.capture());
        verify(keys).insertIfAbsent(signer.keyId(), signer.publicKey(), signer.publicKeyMlDsa(), at);
        byte[] message = LogSigner.headBytes(12, root, at);
        assertThat(IdentitySignatures.verify(signer.publicKey(), signature.getValue(), LogSigner.HEAD_ED25519, message)).isTrue();
        assertThat(IdentitySignatures.verifyMlDsa(signer.publicKeyMlDsa(), signatureMlDsa.getValue(),
                LogSigner.HEAD_ML_DSA, message)).isTrue();
    }

    @Test
    @DisplayName("no new head is signed for an empty tree, for a size already signed, or without a secret")
    void signsNothing() {
        when(leaves.size()).thenReturn(0L);
        assertThat(publisher().signHead()).isFalse();

        when(leaves.size()).thenReturn(12L);
        LogHead signed = mock(LogHead.class);
        when(signed.getTreeSize()).thenReturn(12L);
        when(heads.findFirstByOrderByTreeSizeDesc()).thenReturn(Optional.of(signed));
        assertThat(publisher().signHead()).isFalse();

        signer = new LogSigner(new MessagingProperties(true, "", ""));
        when(heads.findFirstByOrderByTreeSizeDesc()).thenReturn(Optional.empty());
        assertThat(publisher().signHead()).isFalse();

        verify(heads, never()).insertIfAbsent(anyLong(), any(), any(), anyString(), any(), any());
    }

    @Test
    @DisplayName("a full batch is followed by another until everything is sequenced, then the head is signed")
    void publishesEverything() {
        List<KeyLogEntry> batch = new ArrayList<>();
        for (int i = 0; i < LogPublisher.BATCH; i++) {
            batch.add(entry(1, i % 200));
        }
        when(leaves.lockSize()).thenReturn(0L);
        when(keyLog.findUnsequenced(any(Pageable.class))).thenReturn(batch).thenReturn(List.of());
        when(leaves.size()).thenReturn((long) LogPublisher.BATCH);
        when(tree.root(LogPublisher.BATCH)).thenReturn(new byte[32]);

        publisher().publish();

        verify(keyLog, times(2)).findUnsequenced(any(Pageable.class));
        verify(heads).insertIfAbsent(eq((long) LogPublisher.BATCH), any(), any(), anyString(), any(), any());
    }

    @Test
    @DisplayName("with messaging off the job does nothing, and a failure is logged rather than thrown")
    void guards() {
        publisher(new MessagingProperties(false, "", "a log secret")).publish();
        verifyNoInteractions(keyLog, leaves, heads, keys, tree);

        when(leaves.lockSize()).thenThrow(new IllegalStateException("database down"));
        publisher().publish();
        verify(heads, never()).insertIfAbsent(anyLong(), any(), any(), anyString(), any(), any());
    }
}

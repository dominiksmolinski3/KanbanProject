package pl.myproject.kanbanproject2.messaging;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LogServiceTest {

    private static final Instant AT = Instant.parse("2026-12-09T10:00:00Z");

    private ConversationAccess access;
    private LogHeadRepository heads;
    private LogSigningKeyRepository keys;
    private LogLeafRepository leaves;
    private LogService service;

    private static byte[] leaf(long index) {
        return MerkleTree.leafHash(("leaf " + index).getBytes(StandardCharsets.US_ASCII));
    }

    private static LogHead head(long size) {
        LogHead head = new LogHead();
        ReflectionTestUtils.setField(head, "treeSize", size);
        ReflectionTestUtils.setField(head, "rootHash", new byte[32]);
        ReflectionTestUtils.setField(head, "signedAt", AT);
        ReflectionTestUtils.setField(head, "keyId", "0011223344556677");
        ReflectionTestUtils.setField(head, "signature", new byte[]{1});
        ReflectionTestUtils.setField(head, "signatureMlDsa", new byte[]{2});
        return head;
    }

    private static KeyLogEntryDto entry(long id, Long leafIndex) {
        return new KeyLogEntryDto(id, KeyChange.DEVICE_ADDED, new byte[]{1}, null, new byte[]{2}, AT, leafIndex, null, null);
    }

    @BeforeEach
    void setUp() {
        access = mock(ConversationAccess.class);
        heads = mock(LogHeadRepository.class);
        keys = mock(LogSigningKeyRepository.class);
        leaves = mock(LogLeafRepository.class);
        when(leaves.hashesBetween(anyLong(), anyLong())).thenAnswer(call -> {
            List<byte[]> hashes = new ArrayList<>();
            for (long index = call.getArgument(0); index < (long) call.getArgument(1); index++) {
                hashes.add(leaf(index));
            }
            return hashes;
        });
        service = new LogService(access, heads, keys, new KeyLogTree(leaves));
    }

    @Test
    @DisplayName("the head is the newest signed one, and a log that has signed nothing yet says so")
    void head() {
        when(heads.findFirstByOrderByTreeSizeDesc()).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.head()).extracting("identifier")
                .isEqualTo(ExceptionIdentifier.LOG_HEAD_NOT_FOUND);

        when(heads.findFirstByOrderByTreeSizeDesc()).thenReturn(Optional.of(head(9)));
        LogHeadDto dto = service.head();

        assertThat(dto.treeSize()).isEqualTo(9);
        assertThat(dto.keyId()).isEqualTo("0011223344556677");
        assertThat(dto.signature()).containsExactly(1);
        assertThat(dto.signatureMlDsa()).containsExactly(2);
        assertThat(dto.signedAt()).isEqualTo(AT);
    }

    @Test
    @DisplayName("a consistency proof is given only between sizes up to the newest signed head")
    void consistency() {
        when(heads.findFirstByOrderByTreeSizeDesc()).thenReturn(Optional.of(head(9)));

        LogConsistencyDto proof = service.consistency(3, 9);

        assertThat(proof.from()).isEqualTo(3);
        assertThat(proof.to()).isEqualTo(9);
        assertThat(MerkleTree.verifyConsistency(3, 9, proof.proof(), new MerkleTree(LogServiceTest::leaf).root(3),
                new MerkleTree(LogServiceTest::leaf).root(9))).isTrue();
        for (long[] range : new long[][]{{0, 5}, {6, 5}, {3, 10}, {-1, 4}}) {
            assertThatThrownBy(() -> service.consistency(range[0], range[1])).extracting("identifier")
                    .isEqualTo(ExceptionIdentifier.INVALID_LOG_RANGE);
        }
    }

    @Test
    @DisplayName("before any head is signed no range can be proven")
    void consistencyWithoutAHead() {
        when(heads.findFirstByOrderByTreeSizeDesc()).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.consistency(1, 1)).extracting("identifier")
                .isEqualTo(ExceptionIdentifier.INVALID_LOG_RANGE);
    }

    @Test
    @DisplayName("the log keys are listed oldest first")
    void keysList() {
        LogSigningKey key = new LogSigningKey();
        ReflectionTestUtils.setField(key, "keyId", "0011223344556677");
        ReflectionTestUtils.setField(key, "publicKey", new byte[]{3});
        ReflectionTestUtils.setField(key, "publicKeyMlDsa", new byte[]{4});
        ReflectionTestUtils.setField(key, "addedAt", AT);
        when(keys.findAllByOrderByAddedAtAsc()).thenReturn(List.of(key));

        assertThat(service.keys()).usingRecursiveFieldByFieldElementComparator().containsExactly(new LogKeyDto("0011223344556677", new byte[]{3}, new byte[]{4}, AT));
    }

    @Test
    @DisplayName("entries the newest head covers carry an inclusion proof that verifies, the rest are left as they are")
    void proofs() {
        when(heads.findFirstByOrderByTreeSizeDesc()).thenReturn(Optional.of(head(6)));
        MerkleTree reference = new MerkleTree(LogServiceTest::leaf);

        List<KeyLogEntryDto> result = service.withProofs(List.of(entry(1, 2L), entry(2, 6L), entry(3, null)));

        assertThat(result.get(0).treeSize()).isEqualTo(6);
        assertThat(MerkleTree.verifyInclusion(leaf(2), 2, 6, result.get(0).inclusion(), reference.root(6))).isTrue();
        assertThat(result.get(1).inclusion()).isNull();
        assertThat(result.get(1).treeSize()).isNull();
        assertThat(result.get(2).inclusion()).isNull();
        assertThat(result.get(1).leafIndex()).isEqualTo(6L);
    }

    @Test
    @DisplayName("with no signed head the entries come back unchanged")
    void proofsWithoutAHead() {
        when(heads.findFirstByOrderByTreeSizeDesc()).thenReturn(Optional.empty());
        List<KeyLogEntryDto> entries = List.of(entry(1, 0L));

        assertThat(service.withProofs(entries)).isSameAs(entries);
    }

    @Test
    @DisplayName("with messaging off the log answers as if the routes did not exist")
    void messagingOff() {
        doThrow(new GlobalException(ExceptionIdentifier.MESSAGING_UNAVAILABLE)).when(access).requireEnabled();

        assertThatThrownBy(() -> service.head()).extracting("identifier").isEqualTo(ExceptionIdentifier.MESSAGING_UNAVAILABLE);
        assertThatThrownBy(() -> service.consistency(1, 1)).extracting("identifier").isEqualTo(ExceptionIdentifier.MESSAGING_UNAVAILABLE);
        assertThatThrownBy(() -> service.keys()).extracting("identifier").isEqualTo(ExceptionIdentifier.MESSAGING_UNAVAILABLE);
        verifyNoInteractions(heads, keys);
    }
}

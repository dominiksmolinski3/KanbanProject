package pl.myproject.kanbanproject2.messaging;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class LogSignerTest {

    private static final Instant AT = Instant.parse("2026-12-09T10:00:00.123Z");
    private static final byte[] ROOT = new byte[32];

    private static LogSigner signer(String secret) {
        return new LogSigner(new MessagingProperties(true, "", secret));
    }

    @Test
    @DisplayName("without a secret nothing is signed")
    void unconfigured() {
        assertThat(signer("").isConfigured()).isFalse();
        assertThat(signer("   ").isConfigured()).isFalse();
    }

    @Test
    @DisplayName("the same secret always gives the same keys and key id, another secret gives others")
    void keysFollowTheSecret() {
        LogSigner one = signer("a long random log secret");
        LogSigner again = signer("a long random log secret");
        LogSigner other = signer("another log secret");

        assertThat(one.isConfigured()).isTrue();
        assertThat(one.publicKey()).hasSize(IdentitySignatures.KEY_BYTES).isEqualTo(again.publicKey());
        assertThat(one.publicKeyMlDsa()).hasSize(IdentitySignatures.ML_DSA_KEY_BYTES).isEqualTo(again.publicKeyMlDsa());
        assertThat(one.keyId()).hasSize(16).isEqualTo(again.keyId()).isNotEqualTo(other.keyId());
        assertThat(one.publicKey()).isNotEqualTo(other.publicKey());
    }

    @Test
    @DisplayName("a head is signed by both algorithms and each signature verifies under its published key only for that head")
    void signaturesVerify() {
        LogSigner signer = signer("a long random log secret");
        byte[] head = LogSigner.headBytes(7, ROOT, AT);

        LogSigner.HeadSignatures signatures = signer.sign(7, ROOT, AT);

        assertThat(IdentitySignatures.verify(signer.publicKey(), signatures.signature(), LogSigner.HEAD_ED25519, head)).isTrue();
        assertThat(IdentitySignatures.verifyMlDsa(signer.publicKeyMlDsa(), signatures.signatureMlDsa(),
                LogSigner.HEAD_ML_DSA, head)).isTrue();
        byte[] otherSize = LogSigner.headBytes(8, ROOT, AT);
        assertThat(IdentitySignatures.verify(signer.publicKey(), signatures.signature(), LogSigner.HEAD_ED25519, otherSize)).isFalse();
        assertThat(IdentitySignatures.verifyMlDsa(signer.publicKeyMlDsa(), signatures.signatureMlDsa(),
                LogSigner.HEAD_ML_DSA, otherSize)).isFalse();
        assertThat(IdentitySignatures.verify(signer.publicKey(), signatures.signature(), LogSigner.HEAD_ML_DSA, head)).isFalse();
    }

    @Test
    @DisplayName("the signed bytes are the size, the root and the time in milliseconds")
    void headBytes() {
        byte[] root = new byte[32];
        root[0] = 9;

        byte[] bytes = LogSigner.headBytes(258, root, AT);

        assertThat(bytes).hasSize(48);
        assertThat(bytes[6]).isEqualTo((byte) 1);
        assertThat(bytes[7]).isEqualTo((byte) 2);
        assertThat(bytes[8]).isEqualTo((byte) 9);
        assertThat(java.nio.ByteBuffer.wrap(bytes).getLong(40)).isEqualTo(AT.toEpochMilli());
    }
}

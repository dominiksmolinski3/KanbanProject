package pl.myproject.kanbanproject2.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import pl.myproject.kanbanproject2.user.User;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

class IdentitySignaturesTest {

    private final Ed25519TestKeys identity = Ed25519TestKeys.generate();
    private final byte[] deviceKey = Ed25519TestKeys.generate().publicKey();
    private final byte[] credential = Ed25519TestKeys.credential(7);

    @Test
    @DisplayName("accepts the identity's signature over the label and the parts, in order")
    void acceptsTheIdentitySignature() {
        byte[] signature = identity.signDevice(deviceKey, credential);

        assertThat(IdentitySignatures.verify(identity.publicKey(), signature, IdentitySignatures.DEVICE,
                deviceKey, credential)).isTrue();
        assertThat(IdentitySignatures.verify(identity.publicKey(), signature, IdentitySignatures.DEVICE,
                credential, deviceKey)).isFalse();
    }

    @Test
    @DisplayName("a signature made for one purpose is refused for another")
    void labelsSeparatePurposes() {
        byte[] wrapped = {1, 2, 3};
        byte[] recovery = identity.signRecovery(wrapped);
        byte[] pin = identity.signPin(wrapped, new byte[32]);

        assertThat(IdentitySignatures.verify(identity.publicKey(), recovery, IdentitySignatures.RECOVERY, wrapped))
                .isTrue();
        assertThat(IdentitySignatures.verify(identity.publicKey(), recovery, IdentitySignatures.PIN, wrapped,
                new byte[32])).isFalse();
        assertThat(IdentitySignatures.verify(identity.publicKey(), pin, IdentitySignatures.PIN, wrapped,
                new byte[32])).isTrue();
    }

    @Test
    @DisplayName("refuses a signature by another key, or one cut short or missing")
    void refusesAnythingElse() {
        byte[] signature = identity.signDevice(deviceKey, credential);
        byte[] otherKey = Ed25519TestKeys.generate().publicKey();

        assertThat(IdentitySignatures.verify(otherKey, signature, IdentitySignatures.DEVICE, deviceKey, credential))
                .isFalse();
        assertThat(IdentitySignatures.verify(identity.publicKey(), new byte[10], IdentitySignatures.DEVICE,
                deviceKey, credential)).isFalse();
        assertThat(IdentitySignatures.verify(identity.publicKey(), null, IdentitySignatures.DEVICE, deviceKey,
                credential)).isFalse();
        assertThat(IdentitySignatures.verify(new byte[5], signature, IdentitySignatures.DEVICE, deviceKey,
                credential)).isFalse();
    }

    @Test
    @DisplayName("knows a 32-byte Ed25519 key from anything else")
    void recognisesPublicKeys() {
        assertThat(IdentitySignatures.isPublicKey(identity.publicKey())).isTrue();
        assertThat(IdentitySignatures.isPublicKey(new byte[31])).isFalse();
        assertThat(IdentitySignatures.isPublicKey(null)).isFalse();
    }

    @Test
    @DisplayName("verifies an ML-DSA-65 signature over the v2 label, and refuses it under the v1 label")
    void verifiesMlDsa() {
        MlDsaTestKeys mlDsa = MlDsaTestKeys.generate();
        byte[] signature = mlDsa.signDevice(deviceKey, credential);

        assertThat(signature).hasSize(IdentitySignatures.ML_DSA_SIGNATURE_BYTES);
        assertThat(IdentitySignatures.isMlDsaPublicKey(mlDsa.publicKey())).isTrue();
        assertThat(IdentitySignatures.verifyMlDsa(mlDsa.publicKey(), signature, IdentitySignatures.DEVICE_ML_DSA,
                deviceKey, credential)).isTrue();
        assertThat(IdentitySignatures.verifyMlDsa(mlDsa.publicKey(), signature, IdentitySignatures.DEVICE,
                deviceKey, credential)).isFalse();
        assertThat(IdentitySignatures.verifyMlDsa(MlDsaTestKeys.generate().publicKey(), signature,
                IdentitySignatures.DEVICE_ML_DSA, deviceKey, credential)).isFalse();
        assertThat(IdentitySignatures.verifyMlDsa(mlDsa.publicKey(), Arrays.copyOf(signature, 64),
                IdentitySignatures.DEVICE_ML_DSA, deviceKey, credential)).isFalse();
        assertThat(IdentitySignatures.isMlDsaPublicKey(identity.publicKey())).isFalse();
    }

    @Test
    @DisplayName("the raw ML-DSA-65 key is the JDK's encoding minus exactly the prefix we put back")
    void mlDsaPrefixMatchesTheJdk() {
        byte[] encoded = MlDsaTestKeys.generate().pair().getPublic().getEncoded();

        assertThat(encoded).hasSize(22 + IdentitySignatures.ML_DSA_KEY_BYTES);
        assertThat(HexFormat.of().formatHex(Arrays.copyOf(encoded, 22)))
                .isEqualTo("308207b2300b0609608648016503040312038207a100");
    }

    @Test
    @DisplayName("a browser's ML-DSA signature (noble post-quantum) verifies on the JDK")
    void verifiesTheBrowserLibrary() throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/messaging/ml-dsa-noble-vector.json")) {
            JsonNode vector = new ObjectMapper().readTree(in);
            byte[] publicKey = Base64.getDecoder().decode(vector.get("publicKey").asText());
            byte[] signatureKey = Base64.getDecoder().decode(vector.get("signatureKey").asText());
            byte[] deviceCredential = Base64.getDecoder().decode(vector.get("credential").asText());
            byte[] signature = Base64.getDecoder().decode(vector.get("signature").asText());

            assertThat(IdentitySignatures.verifyMlDsa(publicKey, signature, IdentitySignatures.DEVICE_ML_DSA,
                    signatureKey, deviceCredential)).isTrue();
            signature[100] ^= 1;
            assertThat(IdentitySignatures.verifyMlDsa(publicKey, signature, IdentitySignatures.DEVICE_ML_DSA,
                    signatureKey, deviceCredential)).isFalse();
        }
    }

    @Test
    @DisplayName("a hybrid identity needs both signatures; an Ed25519 one needs only its own")
    void hybridNeedsBoth() {
        MlDsaTestKeys mlDsa = MlDsaTestKeys.generate();
        User owner = new User("someone", "someone@example.test", "hashed");
        IdentityKey classic = new IdentityKey(owner, identity.publicKey(), null, Instant.EPOCH);
        IdentityKey hybrid = new IdentityKey(owner, identity.publicKey(), null, Instant.EPOCH);
        hybrid.addMlDsa(mlDsa.publicKey(), MlDsaTestKeys.signBinding(identity, mlDsa.publicKey()),
                mlDsa.signBinding(identity.publicKey()));
        byte[] ed25519 = identity.signDevice(deviceKey, credential);
        byte[] both = mlDsa.signDevice(deviceKey, credential);
        var device = IdentitySignatures.Artifact.DEVICE_KEY;

        assertThat(IdentitySignatures.verify(classic, device, ed25519, null, deviceKey, credential)).isTrue();
        assertThat(IdentitySignatures.verify(hybrid, device, ed25519, null, deviceKey, credential)).isFalse();
        assertThat(IdentitySignatures.verify(hybrid, device, ed25519, both, deviceKey, credential)).isTrue();
        assertThat(IdentitySignatures.verify(hybrid, device, new byte[64], both, deviceKey, credential)).isFalse();
        assertThat(IdentitySignatures.verify(hybrid, IdentitySignatures.Artifact.PIN_WRAP, ed25519, both,
                deviceKey, credential)).isFalse();
    }

    @Test
    @DisplayName("the binding holds only when each key signed both keys")
    void bindingNeedsBothKeys() {
        MlDsaTestKeys mlDsa = MlDsaTestKeys.generate();
        byte[] edBinding = MlDsaTestKeys.signBinding(identity, mlDsa.publicKey());
        byte[] mlBinding = mlDsa.signBinding(identity.publicKey());
        MlDsaTestKeys other = MlDsaTestKeys.generate();

        assertThat(IdentitySignatures.bindingHolds(identity.publicKey(), mlDsa.publicKey(), edBinding, mlBinding))
                .isTrue();
        assertThat(IdentitySignatures.bindingHolds(identity.publicKey(), other.publicKey(), edBinding,
                other.signBinding(identity.publicKey()))).isFalse();
        assertThat(IdentitySignatures.bindingHolds(identity.publicKey(), mlDsa.publicKey(), edBinding,
                other.signBinding(identity.publicKey()))).isFalse();
    }

    @Test
    @DisplayName("a credential names exactly one account and a 128-bit device handle")
    void credentialsNameTheirAccount() {
        assertThat(IdentitySignatures.isCredentialOf(7, credential)).isTrue();
        assertThat(IdentitySignatures.isCredentialOf(70, credential)).isFalse();
        assertThat(IdentitySignatures.isCredentialOf(7, "u7.short".getBytes(StandardCharsets.US_ASCII))).isFalse();
        assertThat(IdentitySignatures.isCredentialOf(7,
                "u7.0123456789ABCDEF0123456789abcdef".getBytes(StandardCharsets.US_ASCII))).isFalse();
        assertThat(IdentitySignatures.isCredentialOf(7,
                "u71.0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.US_ASCII))).isFalse();
    }
}

package pl.myproject.kanbanproject2.messaging;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.HexFormat;
import java.util.regex.Pattern;

final class IdentitySignatures {

    // These labels must match frontend/src/crypto/keys.ts, byte for byte.
    static final byte[] DEVICE = label("KanbanProject messaging device v1");
    static final byte[] PIN = label("KanbanProject messaging PIN v1");
    static final byte[] RECOVERY = label("KanbanProject messaging recovery v1");
    static final byte[] DEVICE_ML_DSA = label("KanbanProject messaging device v2 ML-DSA-65");
    static final byte[] PIN_ML_DSA = label("KanbanProject messaging PIN v2 ML-DSA-65");
    static final byte[] RECOVERY_ML_DSA = label("KanbanProject messaging recovery v2 ML-DSA-65");
    static final byte[] BINDING = label("KanbanProject messaging identity binding v2 Ed25519");
    static final byte[] BINDING_ML_DSA = label("KanbanProject messaging identity binding v2 ML-DSA-65");

    static final int KEY_BYTES = 32;
    static final int SIGNATURE_BYTES = 64;
    static final int ML_DSA_KEY_BYTES = 1952;
    static final int ML_DSA_SIGNATURE_BYTES = 3309;

    enum Artifact {
        DEVICE_KEY(DEVICE, DEVICE_ML_DSA),
        PIN_WRAP(PIN, PIN_ML_DSA),
        RECOVERY_WRAP(RECOVERY, RECOVERY_ML_DSA);

        private final byte[] ed25519Label;
        private final byte[] mlDsaLabel;

        Artifact(byte[] ed25519Label, byte[] mlDsaLabel) {
            this.ed25519Label = ed25519Label;
            this.mlDsaLabel = mlDsaLabel;
        }
    }

    private static final byte[] ED25519_SPKI_PREFIX = HexFormat.of().parseHex("302a300506032b6570032100");
    private static final byte[] ML_DSA_65_SPKI_PREFIX =
            HexFormat.of().parseHex("308207b2300b0609608648016503040312038207a100");
    private static final Pattern DEVICE_HANDLE = Pattern.compile("[0-9a-f]{32}");

    private IdentitySignatures() {
    }

    static boolean isPublicKey(byte[] raw) {
        return publicKey(raw) != null;
    }

    static boolean isMlDsaPublicKey(byte[] raw) {
        return mlDsaPublicKey(raw) != null;
    }

    static boolean verify(byte[] identityKey, byte[] signature, byte[] label, byte[]... parts) {
        PublicKey key = publicKey(identityKey);
        if (key == null || signature == null || signature.length != SIGNATURE_BYTES) {
            return false;
        }
        return verify("Ed25519", key, signature, label, parts);
    }

    static boolean verifyMlDsa(byte[] identityKey, byte[] signature, byte[] label, byte[]... parts) {
        PublicKey key = mlDsaPublicKey(identityKey);
        if (key == null || signature == null || signature.length != ML_DSA_SIGNATURE_BYTES) {
            return false;
        }
        return verify("ML-DSA-65", key, signature, label, parts);
    }

    static boolean verify(IdentityKey identity, Artifact artifact, byte[] signature, byte[] mlDsaSignature,
                          byte[]... parts) {
        if (!verify(identity.getPublicKey(), signature, artifact.ed25519Label, parts)) {
            return false;
        }
        return !identity.isHybrid()
                || verifyMlDsa(identity.getPublicKeyMlDsa(), mlDsaSignature, artifact.mlDsaLabel, parts);
    }

    static boolean bindingHolds(byte[] publicKey, byte[] publicKeyMlDsa, byte[] signature, byte[] mlDsaSignature) {
        return verify(publicKey, signature, BINDING, publicKey, publicKeyMlDsa)
                && verifyMlDsa(publicKeyMlDsa, mlDsaSignature, BINDING_ML_DSA, publicKey, publicKeyMlDsa);
    }

    static boolean isCredentialOf(Integer userId, byte[] credential) {
        String text = new String(credential, StandardCharsets.US_ASCII);
        String prefix = "u" + userId + ".";
        return text.startsWith(prefix) && DEVICE_HANDLE.matcher(text.substring(prefix.length())).matches();
    }

    private static boolean verify(String algorithm, PublicKey key, byte[] signature, byte[] label, byte[]... parts) {
        try {
            Signature verifier = Signature.getInstance(algorithm);
            verifier.initVerify(key);
            verifier.update(label);
            for (byte[] part : parts) {
                verifier.update(part);
            }
            return verifier.verify(signature);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    private static byte[] label(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    private static PublicKey publicKey(byte[] raw) {
        return decode("Ed25519", ED25519_SPKI_PREFIX, KEY_BYTES, raw);
    }

    private static PublicKey mlDsaPublicKey(byte[] raw) {
        return decode("ML-DSA", ML_DSA_65_SPKI_PREFIX, ML_DSA_KEY_BYTES, raw);
    }

    private static PublicKey decode(String algorithm, byte[] prefix, int length, byte[] raw) {
        if (raw == null || raw.length != length) {
            return null;
        }
        byte[] encoded = new byte[prefix.length + length];
        System.arraycopy(prefix, 0, encoded, 0, prefix.length);
        System.arraycopy(raw, 0, encoded, prefix.length, length);
        try {
            return KeyFactory.getInstance(algorithm).generatePublic(new X509EncodedKeySpec(encoded));
        } catch (GeneralSecurityException e) {
            return null;
        }
    }
}

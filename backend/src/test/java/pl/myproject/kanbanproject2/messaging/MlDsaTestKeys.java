package pl.myproject.kanbanproject2.messaging;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;

public record MlDsaTestKeys(KeyPair pair) {

    public static MlDsaTestKeys generate() {
        try {
            return new MlDsaTestKeys(KeyPairGenerator.getInstance("ML-DSA-65").generateKeyPair());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public byte[] publicKey() {
        byte[] encoded = pair.getPublic().getEncoded();
        return Arrays.copyOfRange(encoded, encoded.length - IdentitySignatures.ML_DSA_KEY_BYTES, encoded.length);
    }

    public byte[] signDevice(byte[] signatureKey, byte[] credential) {
        return sign("KanbanProject messaging device v2 ML-DSA-65", signatureKey, credential);
    }

    public byte[] signPin(byte[] wrappedPrivate, byte[] verifier) {
        return sign("KanbanProject messaging PIN v2 ML-DSA-65", wrappedPrivate, verifier);
    }

    public byte[] signRecovery(byte[] wrappedPrivate) {
        return sign("KanbanProject messaging recovery v2 ML-DSA-65", wrappedPrivate);
    }

    public byte[] signBinding(byte[] ed25519Key) {
        return sign("KanbanProject messaging identity binding v2 ML-DSA-65", ed25519Key, publicKey());
    }

    public static byte[] signBinding(Ed25519TestKeys ed25519, byte[] mlDsaKey) {
        return ed25519.sign("KanbanProject messaging identity binding v2 Ed25519", ed25519.publicKey(), mlDsaKey);
    }

    byte[] sign(String label, byte[]... parts) {
        try {
            Signature signer = Signature.getInstance("ML-DSA-65");
            signer.initSign(pair.getPrivate());
            signer.update(label.getBytes(StandardCharsets.US_ASCII));
            for (byte[] part : parts) {
                signer.update(part);
            }
            return signer.sign();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}

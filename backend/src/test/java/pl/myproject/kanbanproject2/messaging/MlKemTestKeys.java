package pl.myproject.kanbanproject2.messaging;

import javax.crypto.Cipher;
import javax.crypto.KEM;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Arrays;

public record MlKemTestKeys(KeyPair pair) {

    private static final int NONCE_BYTES = 12;

    public static MlKemTestKeys generate() {
        try {
            return new MlKemTestKeys(KeyPairGenerator.getInstance("ML-KEM-768").generateKeyPair());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    public static PinEvaluationRequest question(byte[] blinded) {
        return new PinEvaluationRequest(blinded, PinEvaluator.VERSION, generate().publicKey(), null);
    }

    PinEvaluationRequest ask(byte[] blinded, boolean newPin) {
        return new PinEvaluationRequest(blinded, PinEvaluator.VERSION, publicKey(), newPin);
    }

    public byte[] publicKey() {
        byte[] encoded = pair.getPublic().getEncoded();
        return Arrays.copyOfRange(encoded, encoded.length - PinEvaluator.KEM_PUBLIC_BYTES, encoded.length);
    }

    byte[] open(PinEvaluationDto answer, byte[] blinded) throws GeneralSecurityException {
        SecretKey key = KEM.getInstance("ML-KEM").newDecapsulator(pair.getPrivate())
                .decapsulate(answer.encapsulation(), 0, 32, "AES");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, answer.evaluated(), 0, NONCE_BYTES));
        cipher.updateAAD("KanbanProject PIN answer v2".getBytes(StandardCharsets.US_ASCII));
        cipher.updateAAD(blinded);
        return cipher.doFinal(answer.evaluated(), NONCE_BYTES,
                answer.evaluated().length - NONCE_BYTES);
    }
}

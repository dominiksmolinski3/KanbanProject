package pl.myproject.kanbanproject2.messaging;

import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.crypto.Cipher;
import javax.crypto.KEM;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPrivateKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.HexFormat;
import java.util.Optional;

/**
 * Answers a blinded PIN with a secret scalar. Version 2 gives every account a scalar of its own and encrypts the
 * answer to a one-time ML-KEM key, so neither another account nor a recording leads to the scalar behind a PIN.
 * Version 1 only unlocks PINs that were set with it.
 */
@Component
public class PinEvaluator {

    static final String VERSION = "v2";
    static final String V1 = "v1";
    static final int POINT_BYTES = 65;
    static final int KEM_PUBLIC_BYTES = 1184;
    static final int NONCE_BYTES = 12;

    static final byte[] ANSWER_LABEL = "KanbanProject PIN answer v2".getBytes(StandardCharsets.US_ASCII);

    private static final byte[] P256_SPKI_PREFIX =
            HexFormat.of().parseHex("3059301306072a8648ce3d020106082a8648ce3d030107034200");
    private static final byte[] ML_KEM_768_SPKI_PREFIX =
            HexFormat.of().parseHex("308204b2300b0609608648016503040402038204a100");
    private static final byte[] KEY_LABEL_V1 = "KanbanProject PIN key v1".getBytes(StandardCharsets.US_ASCII);
    private static final String KEY_LABEL = "KanbanProject PIN key v2 user ";
    private static final int SECRET_BYTES = 32;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final byte[] secret;
    private final PrivateKey sharedKey;

    public PinEvaluator(MessagingProperties properties) {
        this.secret = StringUtils.hasText(properties.pinKey())
                ? properties.pinKey().getBytes(StandardCharsets.UTF_8)
                : null;
        this.sharedKey = secret == null ? null : privateKey(sha256(KEY_LABEL_V1, secret));
    }

    public boolean isConfigured() {
        return secret != null;
    }

    public Optional<byte[]> evaluateV1(byte[] blinded) {
        return sharedKey == null ? Optional.empty() : agree(sharedKey, blinded);
    }

    public Optional<PinEvaluationDto> evaluate(Integer userId, byte[] blinded, byte[] kemPublic) {
        if (secret == null || kemPublic == null || kemPublic.length != KEM_PUBLIC_BYTES) {
            return Optional.empty();
        }
        return agree(accountKey(userId), blinded).flatMap(answer -> encrypt(answer, blinded, kemPublic));
    }

    private static Optional<byte[]> agree(PrivateKey key, byte[] blinded) {
        if (blinded == null || blinded.length != POINT_BYTES || blinded[0] != 0x04) {
            return Optional.empty();
        }
        try {
            PublicKey point = KeyFactory.getInstance("EC")
                    .generatePublic(new X509EncodedKeySpec(concat(P256_SPKI_PREFIX, blinded)));
            KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
            agreement.init(key);
            agreement.doPhase(point, true);
            return Optional.of(agreement.generateSecret());
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static Optional<PinEvaluationDto> encrypt(byte[] answer, byte[] blinded, byte[] kemPublic) {
        try {
            PublicKey recipient = KeyFactory.getInstance("ML-KEM-768")
                    .generatePublic(new X509EncodedKeySpec(concat(ML_KEM_768_SPKI_PREFIX, kemPublic)));
            KEM.Encapsulated encapsulated =
                    KEM.getInstance("ML-KEM").newEncapsulator(recipient).encapsulate(0, SECRET_BYTES, "AES");
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            byte[] nonce = new byte[NONCE_BYTES];
            RANDOM.nextBytes(nonce);
            cipher.init(Cipher.ENCRYPT_MODE, encapsulated.key(), new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(concat(ANSWER_LABEL, blinded));
            return Optional.of(new PinEvaluationDto(concat(nonce, cipher.doFinal(answer)),
                    encapsulated.encapsulation()));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private PrivateKey accountKey(Integer userId) {
        try {
            Mac mac = Mac.getInstance("HmacSHA512");
            mac.init(new SecretKeySpec(secret, "HmacSHA512"));
            return privateKey(mac.doFinal((KEY_LABEL + userId).getBytes(StandardCharsets.US_ASCII)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA512 is not available", e);
        }
    }

    private static PrivateKey privateKey(byte[] hashed) {
        try {
            AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
            parameters.init(new ECGenParameterSpec("secp256r1"));
            ECParameterSpec curve = parameters.getParameterSpec(ECParameterSpec.class);
            BigInteger order = curve.getOrder();
            BigInteger scalar = new BigInteger(1, hashed).mod(order.subtract(BigInteger.ONE)).add(BigInteger.ONE);
            return KeyFactory.getInstance("EC").generatePrivate(new ECPrivateKeySpec(scalar, curve));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("P-256 is not available", e);
        }
    }

    private static byte[] sha256(byte[] label, byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(concat(label, value));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private static byte[] concat(byte[] first, byte[] second) {
        byte[] joined = new byte[first.length + second.length];
        System.arraycopy(first, 0, joined, 0, first.length);
        System.arraycopy(second, 0, joined, first.length, second.length);
        return joined;
    }
}

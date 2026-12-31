package pl.myproject.kanbanproject2.messaging;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.crypto.AEADBadTagException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PinEvaluatorTest {

    private static final MlKemTestKeys BROWSER = MlKemTestKeys.generate();

    private static final byte[] SALT = "a salt of exactly 32 test bytes.".getBytes(StandardCharsets.US_ASCII);

    private static final byte[] GENERATOR = HexFormat.of().parseHex(
            "046b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c2"
                    + "964fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5");

    private static PinEvaluator withSecret(String secret) {
        return new PinEvaluator(new MessagingProperties(true, secret));
    }

    private static byte[] answer(String secret, int userId, byte[] salt) throws Exception {
        PinEvaluationDto answer = withSecret(secret).evaluate(userId, salt, GENERATOR, BROWSER.publicKey())
                .orElseThrow();
        return BROWSER.open(answer, GENERATOR);
    }

    @Test
    @DisplayName("version 1 answers with the x coordinate the browser's unblinding expects (same vector as pin.test.ts)")
    void matchesTheClientVectorV1() {
        assertThat(withSecret("test-pin-secret").evaluateV1(GENERATOR))
                .hasValueSatisfying(x -> assertThat(HexFormat.of().formatHex(x))
                        .isEqualTo("9dc2918299876cd3b23bf5dab8d64878b286c1a79edbc9c0ccbe517643d67eb8"));
    }

    @Test
    @DisplayName("version 2 answers with the PIN's own scalar (same vector as pin.test.ts)")
    void matchesTheClientVector() throws Exception {
        assertThat(HexFormat.of().formatHex(answer("test-pin-secret", 7, SALT)))
                .isEqualTo("2c5196bbdb981981dc2e07ceff1b137a261ad1a14ea78815a7468cf512d8fa97");
    }

    @Test
    @DisplayName("another account, another secret or another salt gives another answer")
    void dependsOnTheAccountTheSecretAndTheSalt() throws Exception {
        byte[] reference = answer("test-pin-secret", 7, SALT);

        assertThat(answer("test-pin-secret", 7, SALT)).isEqualTo(reference);
        assertThat(answer("test-pin-secret", 8, SALT)).isNotEqualTo(reference);
        assertThat(answer("other", 7, SALT)).isNotEqualTo(reference);
        assertThat(answer("test-pin-secret", 7, new byte[32])).isNotEqualTo(reference);
    }

    @Test
    @DisplayName("only the browser that asked can open the answer, and only for the point it sent")
    void theAnswerIsEncrypted() throws Exception {
        PinEvaluationDto answer = withSecret("test-pin-secret")
                .evaluate(7, SALT, GENERATOR, BROWSER.publicKey()).orElseThrow();
        byte[] otherPoint = GENERATOR.clone();
        otherPoint[64] ^= 1;

        assertThat(BROWSER.open(answer, GENERATOR)).hasSize(32);
        assertThat(answer.evaluated()).hasSize(60);
        assertThat(Arrays.copyOf(answer.evaluated(), 12)).isNotEqualTo(Arrays.copyOf(
                withSecret("test-pin-secret").evaluate(7, SALT, GENERATOR, BROWSER.publicKey()).orElseThrow().evaluated(), 12));
        assertThatThrownBy(() -> BROWSER.open(answer, otherPoint)).isInstanceOf(AEADBadTagException.class);
        assertThatThrownBy(() -> MlKemTestKeys.generate().open(answer, GENERATOR))
                .isInstanceOf(AEADBadTagException.class);
    }

    @Test
    @DisplayName("refuses anything that is not an uncompressed point on P-256")
    void refusesNonPoints() {
        PinEvaluator evaluator = withSecret("test-pin-secret");
        byte[] offCurve = GENERATOR.clone();
        offCurve[64] ^= 1;
        byte[] compressed = new byte[65];
        compressed[0] = 0x02;

        for (byte[] notAPoint : new byte[][]{offCurve, compressed, new byte[33], null}) {
            assertThat(evaluator.evaluateV1(notAPoint)).isEmpty();
            assertThat(evaluator.evaluate(7, SALT, notAPoint, BROWSER.publicKey())).isEmpty();
        }
    }

    @Test
    @DisplayName("refuses to answer without a valid key to encrypt the answer to")
    void refusesBadKemKeys() {
        PinEvaluator evaluator = withSecret("test-pin-secret");
        byte[] coefficientsOutOfRange = new byte[PinEvaluator.KEM_PUBLIC_BYTES];
        Arrays.fill(coefficientsOutOfRange, (byte) 0xff);

        for (byte[] key : new byte[][]{null, new byte[1183], coefficientsOutOfRange}) {
            assertThat(evaluator.evaluate(7, SALT, GENERATOR, key)).isEmpty();
        }
    }

    @Test
    @DisplayName("with no secret configured it answers nothing and says so")
    void unconfigured() {
        PinEvaluator evaluator = withSecret("");

        assertThat(evaluator.isConfigured()).isFalse();
        assertThat(evaluator.evaluateV1(GENERATOR)).isEmpty();
        assertThat(evaluator.evaluate(7, SALT, GENERATOR, BROWSER.publicKey())).isEmpty();
        assertThat(withSecret("x").isConfigured()).isTrue();
    }
}

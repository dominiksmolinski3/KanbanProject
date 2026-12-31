package pl.myproject.kanbanproject2.messaging;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.user.User;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PinServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-19T10:00:00Z");
    private static final byte[] POINT = HexFormat.of().parseHex(
            "046b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c2"
                    + "964fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5");

    private static final byte[] SALT = new byte[32];

    private IdentityKeyRepository identities;
    private IdentityPinRepository pins;
    private PinService service;
    private User caller;
    private Ed25519TestKeys identityKeys;

    private PinService serviceWith(boolean enabled, String secret) {
        var properties = new MessagingProperties(enabled, secret);
        return new PinService(properties, new PinEvaluator(properties), identities, pins,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @BeforeEach
    void setUp() {
        identities = mock(IdentityKeyRepository.class);
        pins = mock(IdentityPinRepository.class);
        service = serviceWith(true, "test-pin-secret");
        caller = new User("someone", "someone@example.test", "hashed");
        caller.setId(7);
        identityKeys = Ed25519TestKeys.generate();
        when(identities.findById(7)).thenReturn(Optional.of(
                new IdentityKey(caller, identityKeys.publicKey(), null, NOW)));
    }

    private static byte[] sha256(byte[] value) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(value);
    }

    private IdentityPin storedPin(byte[] proof, int failures) throws Exception {
        var pin = new IdentityPin(caller, new byte[]{5, 5}, sha256(proof), SALT, NOW);
        ReflectionTestUtils.setField(pin, "failedAttempts", failures);
        return pin;
    }

    @Test
    @DisplayName("without the feature or a configured secret every PIN route answers as if it did not exist")
    void unavailable() {
        for (PinService off : List.of(serviceWith(false, "x"), serviceWith(true, ""))) {
            assertThatThrownBy(() -> off.evaluate(caller, MlKemTestKeys.question(POINT)))
                    .extracting("identifier").isEqualTo(ExceptionIdentifier.MESSAGING_UNAVAILABLE);
            assertThatThrownBy(() -> off.unlock(caller, new PinUnlockRequest(new byte[32])))
                    .extracting("identifier").isEqualTo(ExceptionIdentifier.MESSAGING_UNAVAILABLE);
            assertThatThrownBy(() -> off.setPin(caller, new PinRequest(new byte[1], new byte[32], new byte[64], null, SALT)))
                    .extracting("identifier").isEqualTo(ExceptionIdentifier.MESSAGING_UNAVAILABLE);
        }
        assertThat(serviceWith(true, "").status(caller).available()).isFalse();
    }

    @Test
    @DisplayName("an answer for a new PIN is free, and comes with a salt of its own")
    void answersForANewPinAreFree() throws Exception {
        when(pins.findById(7)).thenReturn(Optional.empty());
        MlKemTestKeys browser = MlKemTestKeys.generate();

        PinEvaluationDto first = service.evaluate(caller, browser.ask(POINT, true));
        PinEvaluationDto second = service.evaluate(caller, browser.ask(POINT, true));

        assertThat(first.salt()).hasSize(32).isNotEqualTo(second.salt());
        assertThat(browser.open(first, POINT)).isNotEqualTo(browser.open(second, POINT));
        verify(pins, never()).spendAttempt(any(), any(Integer.class));
    }

    @Test
    @DisplayName("without a PIN there is nothing to check, so answers cannot be collected for later")
    void noPinToCheck() {
        when(pins.findById(7)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.evaluate(caller, MlKemTestKeys.question(POINT)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.PIN_NOT_SET);
    }

    @Test
    @DisplayName("a set PIN is checked with its own salt, which no free answer uses")
    void freeAnswersDoNotFitTheSetPin() throws Exception {
        MlKemTestKeys browser = MlKemTestKeys.generate();
        when(pins.findById(7)).thenReturn(Optional.empty());
        PinEvaluationDto collected = service.evaluate(caller, browser.ask(POINT, true));
        PinEvaluationDto chosen = service.evaluate(caller, browser.ask(POINT, true));
        byte[] wrapped = {1};
        byte[] verifier = sha256(new byte[]{9});
        IdentityPin pin = storedPin(new byte[]{8}, 10);
        when(pins.findById(7)).thenReturn(Optional.of(pin));
        when(pins.spendAttempt(7, 10)).thenReturn(1);

        service.setPin(caller, new PinRequest(wrapped, verifier, identityKeys.signPin(wrapped, verifier), null,
                chosen.salt()));
        byte[] checked = browser.open(service.evaluate(caller, browser.ask(POINT, false)), POINT);

        assertThat(checked).isEqualTo(browser.open(chosen, POINT)).isNotEqualTo(browser.open(collected, POINT));
        assertThat(browser.open(service.evaluate(caller, browser.ask(POINT, true)), POINT)).isNotEqualTo(checked);
        verify(pins).spendAttempt(7, 10);
    }

    @Test
    @DisplayName("a locked PIN can still be replaced by a browser that holds the identity key")
    void aLockedPinCanBeReplaced() throws Exception {
        IdentityPin pin = storedPin(new byte[32], 10);
        when(pins.findById(7)).thenReturn(Optional.of(pin));
        byte[] wrapped = {1};
        byte[] verifier = sha256(new byte[]{9});

        byte[] salt = service.evaluate(caller, MlKemTestKeys.generate().ask(POINT, true)).salt();
        service.setPin(caller, new PinRequest(wrapped, verifier, identityKeys.signPin(wrapped, verifier), null, salt));

        assertThat(service.status(caller).attemptsLeft()).isEqualTo(10);
    }

    @Test
    @DisplayName("each evaluation of a set PIN is charged, and once ten are spent the PIN is locked")
    void evaluationsAreCharged() throws Exception {
        when(pins.findById(7)).thenReturn(Optional.of(storedPin(new byte[32], 0)));
        when(pins.spendAttempt(7, 10)).thenReturn(1, 0);

        assertThat(service.evaluate(caller, MlKemTestKeys.question(POINT)).evaluated()).hasSize(60);
        assertThatThrownBy(() -> service.evaluate(caller, MlKemTestKeys.question(POINT)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.PIN_LOCKED);
    }

    @Test
    @DisplayName("a blinded value that is not a point is refused")
    void notAPoint() {
        byte[] offCurve = POINT.clone();
        offCurve[64] ^= 1;

        assertThatThrownBy(() -> service.evaluate(caller, MlKemTestKeys.generate().ask(offCurve, true)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.INVALID_CRYPTO_KEY);
    }

    @Test
    @DisplayName("a PIN is stored only when the identity key signed it, and setting one refunds every attempt")
    void settingAPin() throws Exception {
        byte[] wrapped = {1, 2, 3};
        byte[] verifier = sha256(new byte[]{9});
        IdentityPin existing = storedPin(new byte[]{8}, 6);
        when(pins.findById(7)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.setPin(caller,
                new PinRequest(wrapped, verifier, Ed25519TestKeys.generate().signPin(wrapped, verifier), null, SALT)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.INVALID_CRYPTO_KEY);
        verify(pins, never()).save(any());

        PinStatusDto status = service.setPin(caller, new PinRequest(wrapped, verifier,
                identityKeys.signPin(wrapped, verifier), null, SALT));

        assertThat(status).isEqualTo(new PinStatusDto(true, true, 10));
        assertThat(existing.getFailedAttempts()).isZero();
        assertThat(existing.getWrappedPrivate()).containsExactly(1, 2, 3);
        verify(pins).save(existing);
    }

    @Test
    @DisplayName("a hybrid identity's PIN needs the ML-DSA signature as well")
    void hybridPinNeedsBoth() throws Exception {
        MlDsaTestKeys mlDsa = MlDsaTestKeys.generate();
        IdentityKey hybrid = new IdentityKey(caller, identityKeys.publicKey(), null, NOW);
        hybrid.addMlDsa(mlDsa.publicKey(), MlDsaTestKeys.signBinding(identityKeys, mlDsa.publicKey()),
                mlDsa.signBinding(identityKeys.publicKey()));
        when(identities.findById(7)).thenReturn(Optional.of(hybrid));
        when(pins.findById(7)).thenReturn(Optional.empty());
        byte[] wrapped = {1};
        byte[] verifier = sha256(new byte[]{9});
        byte[] signature = identityKeys.signPin(wrapped, verifier);

        assertThatThrownBy(() -> service.setPin(caller, new PinRequest(wrapped, verifier, signature, null, SALT)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.INVALID_CRYPTO_KEY);
        service.setPin(caller, new PinRequest(wrapped, verifier, signature, mlDsa.signPin(wrapped, verifier), SALT));
        verify(pins).save(any(IdentityPin.class));
    }

    @Test
    @DisplayName("a first PIN creates its row; there is none to set before an identity exists")
    void firstPin() throws Exception {
        byte[] wrapped = {1};
        byte[] verifier = sha256(new byte[]{9});
        when(pins.findById(7)).thenReturn(Optional.empty());

        service.setPin(caller, new PinRequest(wrapped, verifier, identityKeys.signPin(wrapped, verifier), null, SALT));
        verify(pins).save(any(IdentityPin.class));

        when(identities.findById(7)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.setPin(caller, new PinRequest(wrapped, verifier, new byte[64], null, SALT)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.IDENTITY_KEY_NOT_FOUND);
    }

    @Test
    @DisplayName("the right proof hands back the PIN-wrapped key and refunds the attempts spent")
    void unlocking() throws Exception {
        byte[] proof = new byte[32];
        proof[0] = 4;
        IdentityPin pin = storedPin(proof, 3);
        when(pins.findById(7)).thenReturn(Optional.of(pin));

        IdentityBackupDto unlocked = service.unlock(caller, new PinUnlockRequest(proof));

        assertThat(unlocked.wrappedPrivate()).containsExactly(5, 5);
        assertThat(unlocked.publicKey()).isEqualTo(identityKeys.publicKey());
        assertThat(pin.getFailedAttempts()).isZero();
        assertThat(service.status(caller)).isEqualTo(new PinStatusDto(true, true, 10));
    }

    @Test
    @DisplayName("the tenth guess can still be right")
    void theLastGuessCounts() throws Exception {
        byte[] proof = new byte[32];
        when(pins.findById(7)).thenReturn(Optional.of(storedPin(proof, 10)));

        assertThat(service.unlock(caller, new PinUnlockRequest(proof)).wrappedPrivate()).containsExactly(5, 5);
    }

    @Test
    @DisplayName("a wrong proof keeps the attempt spent, and the last wrong one says the PIN is locked")
    void wrongProof() throws Exception {
        byte[] proof = new byte[32];
        byte[] wrong = new byte[32];
        wrong[31] = 1;
        IdentityPin pin = storedPin(proof, 4);
        when(pins.findById(7)).thenReturn(Optional.of(pin));

        assertThatThrownBy(() -> service.unlock(caller, new PinUnlockRequest(wrong)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.PIN_INCORRECT);
        assertThat(service.status(caller).attemptsLeft()).isEqualTo(6);

        when(pins.findById(7)).thenReturn(Optional.of(storedPin(proof, 10)));
        assertThatThrownBy(() -> service.unlock(caller, new PinUnlockRequest(wrong)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.PIN_LOCKED);
        verify(pins, never()).save(any());
    }

    @Test
    @DisplayName("a page that speaks v1 can neither set a PIN nor evaluate for one, and no version means v1")
    void oldVersionSetsNothing() throws Exception {
        byte[] wrapped = {1};
        byte[] verifier = sha256(new byte[]{9});
        byte[] signature = identityKeys.signPin(wrapped, verifier);

        for (Optional<IdentityPin> pin : List.of(Optional.<IdentityPin>empty(), Optional.of(storedPin(verifier, 0)))) {
            when(pins.findById(7)).thenReturn(pin);
            for (String version : new String[]{"v1", null, "v3"}) {
                for (Boolean newPin : new Boolean[]{null, true}) {
                    assertThatThrownBy(() -> service.evaluate(caller,
                            new PinEvaluationRequest(POINT, version, null, newPin)))
                            .extracting("identifier").isEqualTo(ExceptionIdentifier.PIN_VERSION_MISMATCH);
                }
                assertThatThrownBy(() -> service.setPin(caller, new PinRequest(wrapped, verifier, signature, null, version, SALT)))
                        .extracting("identifier").isEqualTo(ExceptionIdentifier.PIN_VERSION_MISMATCH);
            }
        }
        verify(pins, never()).save(any());
        verify(pins, never()).spendAttempt(any(), any(Integer.class));
    }

    @Test
    @DisplayName("a PIN set under v1 still unlocks with v1, and setting it again moves it to v2")
    void v1PinKeepsWorkingUntilSetAgain() throws Exception {
        byte[] proof = new byte[32];
        IdentityPin pin = storedPin(proof, 2);
        ReflectionTestUtils.setField(pin, "evaluatorVersion", "v1");
        when(pins.findById(7)).thenReturn(Optional.of(pin));
        when(pins.spendAttempt(7, 10)).thenReturn(1);

        assertThat(service.status(caller)).isEqualTo(new PinStatusDto(true, true, 8, "v1", true));
        PinEvaluationDto answer = service.evaluate(caller, new PinEvaluationRequest(POINT, "v1", null, null));
        assertThat(answer.evaluated()).hasSize(32);
        assertThat(answer.encapsulation()).isNull();
        assertThat(service.unlock(caller, new PinUnlockRequest(proof)).wrappedPrivate()).containsExactly(5, 5);

        byte[] wrapped = {1};
        byte[] verifier = sha256(new byte[]{9});
        service.setPin(caller, new PinRequest(wrapped, verifier, identityKeys.signPin(wrapped, verifier), null, SALT));

        assertThat(service.status(caller)).isEqualTo(new PinStatusDto(true, true, 10, "v2", false));
        assertThatThrownBy(() -> service.evaluate(caller, new PinEvaluationRequest(POINT, "v1", null, null)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.PIN_VERSION_MISMATCH);
    }

    @Test
    @DisplayName("a v1 PIN cannot be checked with v2, so nobody collects v2 proofs before the move")
    void aV1PinIsNotCheckedWithV2() throws Exception {
        IdentityPin pin = storedPin(new byte[32], 0);
        ReflectionTestUtils.setField(pin, "evaluatorVersion", "v1");
        when(pins.findById(7)).thenReturn(Optional.of(pin));

        assertThatThrownBy(() -> service.evaluate(caller, MlKemTestKeys.question(POINT)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.PIN_NOT_SET);
        verify(pins, never()).spendAttempt(any(), any(Integer.class));
    }

    @Test
    @DisplayName("a v2 question without a key for the answer is refused, and so is a new PIN without a salt")
    void incompleteRequests() {
        assertThatThrownBy(() -> service.evaluate(caller, new PinEvaluationRequest(POINT, "v2", null, true)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.INVALID_CRYPTO_KEY);
        assertThatThrownBy(() -> service.setPin(caller,
                new PinRequest(new byte[1], new byte[32], new byte[64], null, null)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.INVALID_CRYPTO_KEY);
    }

    @Test
    @DisplayName("there is nothing to unlock on an account with no PIN")
    void noPin() {
        when(pins.findById(7)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.unlock(caller, new PinUnlockRequest(new byte[32])))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.PIN_NOT_SET);
        assertThat(service.status(caller)).isEqualTo(new PinStatusDto(true, false, 10));
    }
}

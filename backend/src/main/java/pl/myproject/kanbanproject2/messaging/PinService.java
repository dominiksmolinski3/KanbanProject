package pl.myproject.kanbanproject2.messaging;

import jakarta.transaction.Transactional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.user.User;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.Optional;

@Slf4j
@Service
public class PinService {

    static final int VERIFIER_BYTES = 32;
    static final int MAX_ATTEMPTS = 10;

    private final MessagingProperties properties;
    private final PinEvaluator evaluator;
    private final IdentityKeyRepository identities;
    private final IdentityPinRepository pins;
    private final Clock clock;

    @Autowired
    public PinService(MessagingProperties properties, PinEvaluator evaluator, IdentityKeyRepository identities,
                      IdentityPinRepository pins) {
        this(properties, evaluator, identities, pins, Clock.systemUTC());
    }

    PinService(MessagingProperties properties, PinEvaluator evaluator, IdentityKeyRepository identities,
               IdentityPinRepository pins, Clock clock) {
        this.properties = properties;
        this.evaluator = evaluator;
        this.identities = identities;
        this.pins = pins;
        this.clock = clock;
    }

    public PinStatusDto status(User caller) {
        boolean available = evaluator.isConfigured();
        return pins.findById(caller.getId())
                .map(pin -> new PinStatusDto(available, true, Math.max(0, MAX_ATTEMPTS - pin.getFailedAttempts()),
                        pin.getEvaluatorVersion(), !pin.isCurrent()))
                .orElseGet(() -> new PinStatusDto(available, false, MAX_ATTEMPTS));
    }

    // Once a PIN is set every evaluation is charged as a guess; a correct unlock or a new PIN refunds them.
    @Transactional
    public PinEvaluationDto evaluate(User caller, PinEvaluationRequest request) {
        requireAvailable();
        String version = versionOf(request.version());
        Optional<IdentityPin> pin = pins.findById(caller.getId());
        if (pin.filter(set -> set.getEvaluatorVersion().equals(version)).isEmpty()) {
            requireCurrentVersion(version);
        }
        if (pin.isPresent() && pins.spendAttempt(caller.getId(), MAX_ATTEMPTS) == 0) {
            throw locked();
        }
        return (PinEvaluator.V1.equals(version)
                ? evaluator.evaluateV1(request.blinded()).map(evaluated -> new PinEvaluationDto(evaluated, null))
                : evaluator.evaluate(caller.getId(), request.blinded(), request.kemPublic()))
                .orElseThrow(() -> new GlobalException(ExceptionIdentifier.INVALID_CRYPTO_KEY,
                        "The blinded PIN or the key for the answer is not valid"));
    }

    @Transactional
    public PinStatusDto setPin(User caller, PinRequest request) {
        requireAvailable();
        requireCurrentVersion(versionOf(request.version()));
        IdentityKey identity = identities.findById(caller.getId())
                .orElseThrow(() -> new GlobalException(ExceptionIdentifier.IDENTITY_KEY_NOT_FOUND,
                        "This account has no messaging identity key yet"));
        if (!IdentitySignatures.verify(identity, IdentitySignatures.Artifact.PIN_WRAP, request.signature(),
                request.signatureMlDsa(), request.wrappedPrivate(), request.verifier())) {
            throw new GlobalException(ExceptionIdentifier.INVALID_CRYPTO_KEY,
                    "The PIN is not signed by the identity key");
        }
        IdentityPin pin = pins.findById(caller.getId())
                .map(existing -> {
                    existing.replace(request.wrappedPrivate(), request.verifier(), clock.instant());
                    return existing;
                })
                .orElseGet(() -> new IdentityPin(caller, request.wrappedPrivate(), request.verifier(), clock.instant()));
        pins.save(pin);
        log.info("Set a messaging PIN for user {}", caller.getId());
        return new PinStatusDto(true, true, MAX_ATTEMPTS);
    }

    @Transactional
    public IdentityBackupDto unlock(User caller, PinUnlockRequest request) {
        requireAvailable();
        IdentityPin pin = pins.findById(caller.getId())
                .orElseThrow(() -> new GlobalException(ExceptionIdentifier.PIN_NOT_SET,
                        "This account has no PIN set"));
        if (!MessageDigest.isEqual(pin.getVerifier(), sha256(request.proof()))) {
            int left = MAX_ATTEMPTS - pin.getFailedAttempts();
            if (left <= 0) {
                throw locked();
            }
            throw new GlobalException(ExceptionIdentifier.PIN_INCORRECT,
                    "Wrong PIN, attempts left: " + left);
        }
        pin.unlocked();
        pins.save(pin);
        IdentityKey identity = identities.findById(caller.getId())
                .orElseThrow(() -> new GlobalException(ExceptionIdentifier.IDENTITY_KEY_NOT_FOUND,
                        "This account has no messaging identity key yet"));
        return new IdentityBackupDto(identity.getPublicKey(), pin.getWrappedPrivate());
    }

    private void requireAvailable() {
        if (!properties.enabled() || !evaluator.isConfigured()) {
            throw new GlobalException(ExceptionIdentifier.MESSAGING_UNAVAILABLE, "The messaging PIN is not available");
        }
    }

    private static String versionOf(String requested) {
        return requested == null ? PinEvaluator.V1 : requested;
    }

    private static void requireCurrentVersion(String version) {
        if (!PinEvaluator.VERSION.equals(version)) {
            throw new GlobalException(ExceptionIdentifier.PIN_VERSION_MISMATCH,
                    "This page checks the PIN with version " + version + ", the server with " + PinEvaluator.VERSION
                            + "; reload the page");
        }
    }

    private static GlobalException locked() {
        return new GlobalException(ExceptionIdentifier.PIN_LOCKED,
                "The PIN is locked after too many attempts; use the recovery key");
    }

    private static byte[] sha256(byte[] value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}

package pl.myproject.kanbanproject2.messaging;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record PinRequest(
        @NotNull @Size(min = 1, max = 1024) byte[] wrappedPrivate,
        @NotNull @Size(min = PinService.VERIFIER_BYTES, max = PinService.VERIFIER_BYTES) byte[] verifier,
        @NotNull @Size(min = IdentitySignatures.SIGNATURE_BYTES, max = IdentitySignatures.SIGNATURE_BYTES)
        byte[] signature,
        @Size(min = IdentitySignatures.ML_DSA_SIGNATURE_BYTES, max = IdentitySignatures.ML_DSA_SIGNATURE_BYTES)
        byte[] signatureMlDsa,
        @Size(max = 16) String version) {

    public PinRequest(byte[] wrappedPrivate, byte[] verifier, byte[] signature) {
        this(wrappedPrivate, verifier, signature, null, PinEvaluator.VERSION);
    }

    public PinRequest(byte[] wrappedPrivate, byte[] verifier, byte[] signature, byte[] signatureMlDsa) {
        this(wrappedPrivate, verifier, signature, signatureMlDsa, PinEvaluator.VERSION);
    }

    public PinRequest(byte[] wrappedPrivate, byte[] verifier, byte[] signature, String version) {
        this(wrappedPrivate, verifier, signature, null, version);
    }
}

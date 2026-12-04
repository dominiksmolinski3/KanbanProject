package pl.myproject.kanbanproject2.messaging;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record IdentityKeyRequest(
        @NotNull @Size(min = IdentitySignatures.KEY_BYTES, max = IdentitySignatures.KEY_BYTES) byte[] publicKey,
        @Size(min = 1, max = 1024) byte[] wrappedPrivate,
        @Size(min = IdentitySignatures.ML_DSA_KEY_BYTES, max = IdentitySignatures.ML_DSA_KEY_BYTES)
        byte[] publicKeyMlDsa,
        @Size(min = IdentitySignatures.SIGNATURE_BYTES, max = IdentitySignatures.SIGNATURE_BYTES)
        byte[] bindingSignature,
        @Size(min = IdentitySignatures.ML_DSA_SIGNATURE_BYTES, max = IdentitySignatures.ML_DSA_SIGNATURE_BYTES)
        byte[] bindingSignatureMlDsa) {

    public IdentityKeyRequest(byte[] publicKey, byte[] wrappedPrivate) {
        this(publicKey, wrappedPrivate, null, null, null);
    }
}

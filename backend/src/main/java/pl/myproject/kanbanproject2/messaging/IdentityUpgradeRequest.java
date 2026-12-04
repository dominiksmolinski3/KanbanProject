package pl.myproject.kanbanproject2.messaging;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

public record IdentityUpgradeRequest(
        @NotNull @Size(min = IdentitySignatures.ML_DSA_KEY_BYTES, max = IdentitySignatures.ML_DSA_KEY_BYTES)
        byte[] publicKeyMlDsa,
        @NotNull @Size(min = IdentitySignatures.SIGNATURE_BYTES, max = IdentitySignatures.SIGNATURE_BYTES)
        byte[] bindingSignature,
        @NotNull @Size(min = IdentitySignatures.ML_DSA_SIGNATURE_BYTES, max = IdentitySignatures.ML_DSA_SIGNATURE_BYTES)
        byte[] bindingSignatureMlDsa,
        @NotNull @Size(max = 100) List<@Valid @NotNull DeviceSignature> devices) {

    public record DeviceSignature(
            @NotNull Long id,
            @NotNull @Size(min = IdentitySignatures.ML_DSA_SIGNATURE_BYTES,
                    max = IdentitySignatures.ML_DSA_SIGNATURE_BYTES) byte[] identitySignatureMlDsa) {
    }
}

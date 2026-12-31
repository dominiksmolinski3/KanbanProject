package pl.myproject.kanbanproject2.messaging;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record PinEvaluationRequest(
        @NotNull @Size(min = PinEvaluator.POINT_BYTES, max = PinEvaluator.POINT_BYTES) byte[] blinded,
        @Size(max = 16) String version,
        @Size(min = PinEvaluator.KEM_PUBLIC_BYTES, max = PinEvaluator.KEM_PUBLIC_BYTES) byte[] kemPublic,
        Boolean newPin) {
}

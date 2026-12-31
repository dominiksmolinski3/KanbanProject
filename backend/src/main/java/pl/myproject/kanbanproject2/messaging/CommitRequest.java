package pl.myproject.kanbanproject2.messaging;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.util.List;

public record CommitRequest(
        @NotNull Long deviceId,
        @NotNull @PositiveOrZero Long epoch,
        @NotNull @Size(min = 1, max = MessageDeliveryService.MAX_HANDSHAKE_BYTES) byte[] body,
        @Size(max = MessageDeliveryService.MAX_HANDSHAKE_BYTES) byte[] welcome,
        @Size(max = MessageDeliveryService.MAX_CLAIM) List<@NotNull Long> welcomeDeviceIds,
        Integer suite,
        @Valid ReplacedGroup replaces) {

    public CommitRequest(Long deviceId, Long epoch, byte[] body, byte[] welcome, List<Long> welcomeDeviceIds) {
        this(deviceId, epoch, body, welcome, welcomeDeviceIds, null);
    }

    public CommitRequest(Long deviceId, Long epoch, byte[] body, byte[] welcome, List<Long> welcomeDeviceIds,
                         Integer suite) {
        this(deviceId, epoch, body, welcome, welcomeDeviceIds, suite, null);
    }
}

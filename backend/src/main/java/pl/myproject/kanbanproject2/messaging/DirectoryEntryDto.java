package pl.myproject.kanbanproject2.messaging;

import java.util.List;

public record DirectoryEntryDto(Integer userId, byte[] identityKey, List<DirectoryDeviceDto> devices,
                                byte[] identityKeyMlDsa, byte[] bindingSignature, byte[] bindingSignatureMlDsa) {

    public DirectoryEntryDto(Integer userId, byte[] identityKey, List<DirectoryDeviceDto> devices) {
        this(userId, identityKey, devices, null, null, null);
    }
}

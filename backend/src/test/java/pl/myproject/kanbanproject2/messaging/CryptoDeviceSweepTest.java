package pl.myproject.kanbanproject2.messaging;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CryptoDeviceSweepTest {

    @Test
    @DisplayName("revokes devices unused for 180 days, then drops the key packages of every revoked device")
    void revokesThenDeletes() {
        Instant now = Instant.parse("2026-11-19T04:15:00Z");
        CryptoDeviceRepository devices = mock(CryptoDeviceRepository.class);
        KeyPackageRepository keyPackages = mock(KeyPackageRepository.class);
        List<CryptoDevice> unused = List.of(mock(CryptoDevice.class), mock(CryptoDevice.class));
        when(devices.lockUnusedSince(now.minus(Duration.ofDays(180)))).thenReturn(unused);
        when(devices.revokeAll(unused, now)).thenReturn(2);
        when(keyPackages.deleteOfRevokedDevices()).thenReturn(150);
        KeyDirectory keyDirectory = mock(KeyDirectory.class);

        new CryptoDeviceSweep(devices, keyPackages, keyDirectory, Clock.fixed(now, ZoneOffset.UTC)).sweep();

        InOrder order = inOrder(devices, keyDirectory, keyPackages);
        order.verify(devices).lockUnusedSince(now.minus(Duration.ofDays(180)));
        order.verify(devices).revokeAll(unused, now);
        order.verify(keyDirectory).devicesRevoked(unused, now);
        order.verify(keyPackages).deleteOfRevokedDevices();
    }

    @Test
    @DisplayName("a quiet night changes nothing and says nothing")
    void quietNight() {
        CryptoDeviceRepository devices = mock(CryptoDeviceRepository.class);
        KeyPackageRepository keyPackages = mock(KeyPackageRepository.class);

        when(devices.lockUnusedSince(any())).thenReturn(List.of());

        new CryptoDeviceSweep(devices, keyPackages, mock(KeyDirectory.class)).sweep();

        verify(devices, never()).revokeAll(any(), any());
        verify(keyPackages).deleteOfRevokedDevices();
    }
}

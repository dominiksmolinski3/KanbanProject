package pl.myproject.kanbanproject2.messaging;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionOperations;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.storage.BlobStore;
import pl.myproject.kanbanproject2.storage.BlobStoreException;
import pl.myproject.kanbanproject2.user.User;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static pl.myproject.kanbanproject2.messaging.MessagingFixtures.NOW;
import static pl.myproject.kanbanproject2.messaging.MessagingFixtures.user;

class HistoryBackupServiceTest {

    private final User ania = user(1, "Ania");

    private ConversationAccess access;
    private IdentityKeyRepository identities;
    private HistoryBackupRepository backups;
    private BlobStore store;
    private HistoryBackupService service;

    @BeforeEach
    void setUp() {
        access = mock(ConversationAccess.class);
        identities = mock(IdentityKeyRepository.class);
        backups = mock(HistoryBackupRepository.class);
        store = mock(BlobStore.class);
        when(identities.existsById(1)).thenReturn(true);
        when(store.isConfigured()).thenReturn(true);
        when(backups.findById(1)).thenReturn(Optional.empty());
        when(backups.lockByUserId(1)).thenReturn(Optional.empty());
        doAnswer(call -> call.getArgument(0)).when(backups).saveAndFlush(any());
        service = new HistoryBackupService(access, identities, backups, store,
                TransactionOperations.withoutTransaction(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static MockMultipartFile file(int size) {
        return new MockMultipartFile("file", "backup", "application/octet-stream", new byte[size]);
    }

    private String storedBlobName() {
        ArgumentCaptor<String> name = ArgumentCaptor.forClass(String.class);
        verify(store).put(name.capture(), eq("application/octet-stream"), any(InputStream.class), anyLong());
        return name.getValue();
    }

    @Test
    @DisplayName("the first backup is stored under the account as version 1")
    void firstBackup() {
        HistoryBackupDto saved = service.store(ania, 0, file(64));

        assertThat(saved).isEqualTo(new HistoryBackupDto(1, 64, NOW));
        assertThat(storedBlobName()).startsWith("history-backups/1/");
        verify(store, never()).remove(anyString());
    }

    @Test
    @DisplayName("a newer backup replaces the old one, whose bytes are removed once the row points elsewhere")
    void replacesTheOldBackup() {
        HistoryBackup current = new HistoryBackup(1, "history-backups/1/old", 10, NOW.minusSeconds(60));
        when(backups.findById(1)).thenReturn(Optional.of(current));
        when(backups.lockByUserId(1)).thenReturn(Optional.of(current));

        HistoryBackupDto saved = service.store(ania, 1, file(20));

        assertThat(saved).isEqualTo(new HistoryBackupDto(2, 20, NOW));
        assertThat(current.getBlobName()).isEqualTo(storedBlobName());
        verify(store).remove("history-backups/1/old");
    }

    @Test
    @DisplayName("a backup made from an older version is refused before anything is uploaded")
    void staleVersionIsRefused() {
        HistoryBackup current = new HistoryBackup(1, "history-backups/1/old", 10, NOW);
        current.replace("history-backups/1/newer", 12, NOW);
        when(backups.findById(1)).thenReturn(Optional.of(current));

        assertThatThrownBy(() -> service.store(ania, 1, file(20)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.HISTORY_BACKUP_CONFLICT);
        verify(store, never()).put(anyString(), anyString(), any(), anyLong());
    }

    @Test
    @DisplayName("when another device saves first during the upload, the new bytes are removed and it is a conflict")
    void lostRaceRemovesTheUpload() {
        HistoryBackup winner = new HistoryBackup(1, "history-backups/1/winner", 10, NOW);
        when(backups.lockByUserId(1)).thenReturn(Optional.of(winner));

        assertThatThrownBy(() -> service.store(ania, 0, file(20)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.HISTORY_BACKUP_CONFLICT);
        String uploaded = storedBlobName();
        verify(store).remove(uploaded);
        assertThat(winner.getBlobName()).isEqualTo("history-backups/1/winner");
    }

    @Test
    @DisplayName("a backup over 10 MB or an empty one is refused")
    void sizeLimits() {
        assertThatThrownBy(() -> service.store(ania, 0, file((int) HistoryBackupService.MAX_BACKUP_BYTES + 1)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.HISTORY_BACKUP_TOO_LARGE);
        assertThatThrownBy(() -> service.store(ania, 0, file(0)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.INVALID_ATTACHMENT);
        verify(store, never()).put(anyString(), anyString(), any(), anyLong());
    }

    @Test
    @DisplayName("there is nothing to back up before messaging is set up, or without file storage")
    void needsAnIdentityAndStorage() {
        when(identities.existsById(1)).thenReturn(false);
        assertThatThrownBy(() -> service.store(ania, 0, file(8)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.IDENTITY_KEY_NOT_FOUND);

        when(identities.existsById(1)).thenReturn(true);
        when(store.isConfigured()).thenReturn(false);
        assertThatThrownBy(() -> service.store(ania, 0, file(8)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.ATTACHMENT_STORAGE_UNAVAILABLE);
    }

    @Test
    @DisplayName("with messaging off every call answers as if the routes did not exist")
    void messagingOff() {
        doThrow(new GlobalException(ExceptionIdentifier.MESSAGING_UNAVAILABLE)).when(access).requireEnabled();

        assertThatThrownBy(() -> service.store(ania, 0, file(8)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.MESSAGING_UNAVAILABLE);
        assertThatThrownBy(() -> service.content(ania))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.MESSAGING_UNAVAILABLE);
        assertThatThrownBy(() -> service.delete(ania))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.MESSAGING_UNAVAILABLE);
    }

    @Test
    @DisplayName("a failed upload is reported and leaves no row behind")
    void failedUpload() {
        doThrow(new BlobStoreException("down", null)).when(store).put(anyString(), anyString(), any(), anyLong());

        assertThatThrownBy(() -> service.store(ania, 0, file(8)))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.FILE_UPLOAD_FAILED);
        verify(backups, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("the backup reads back with its size and version")
    void content() throws IOException {
        HistoryBackup current = new HistoryBackup(1, "history-backups/1/a", 3, NOW);
        when(backups.findById(1)).thenReturn(Optional.of(current));
        when(store.read("history-backups/1/a")).thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3}));

        HistoryBackupContent content = service.content(ania);

        assertThat(content.size()).isEqualTo(3);
        assertThat(content.version()).isEqualTo(1);
        assertThat(content.stream().readAllBytes()).containsExactly(1, 2, 3);
    }

    @Test
    @DisplayName("an account with no backup reads as not found, and an unreadable one as a server error")
    void contentMissingOrUnreadable() {
        assertThatThrownBy(() -> service.content(ania))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.HISTORY_BACKUP_NOT_FOUND);

        when(backups.findById(1)).thenReturn(Optional.of(new HistoryBackup(1, "history-backups/1/a", 3, NOW)));
        when(store.read("history-backups/1/a")).thenThrow(new BlobStoreException("gone", null));
        assertThatThrownBy(() -> service.content(ania))
                .extracting("identifier").isEqualTo(ExceptionIdentifier.FILE_UPLOAD_FAILED);
    }

    @Test
    @DisplayName("turning backups off deletes the row and its bytes, and is harmless when there is none")
    void delete() {
        HistoryBackup current = new HistoryBackup(1, "history-backups/1/a", 3, NOW);
        when(backups.lockByUserId(1)).thenReturn(Optional.of(current));
        doThrow(new BlobStoreException("busy", null)).when(store).remove("history-backups/1/a");

        service.delete(ania);

        verify(backups).delete(current);
        verify(store).remove("history-backups/1/a");

        when(backups.lockByUserId(1)).thenReturn(Optional.empty());
        service.delete(ania);
        verify(store).remove(anyString());
    }
}

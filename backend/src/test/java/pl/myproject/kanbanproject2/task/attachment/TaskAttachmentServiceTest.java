package pl.myproject.kanbanproject2.task.attachment;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpRange;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.multipart.MultipartFile;
import pl.myproject.kanbanproject2.board.Board;
import pl.myproject.kanbanproject2.board.BoardTasksDeleting;
import pl.myproject.kanbanproject2.board.TenancyFixtures;
import pl.myproject.kanbanproject2.board.event.BoardEventPublisher;
import pl.myproject.kanbanproject2.config.BlobStorageProperties;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.storage.BlobRemoval;
import pl.myproject.kanbanproject2.storage.BlobStore;
import pl.myproject.kanbanproject2.storage.BlobStoreException;
import pl.myproject.kanbanproject2.task.Task;
import pl.myproject.kanbanproject2.task.TaskRepository;
import pl.myproject.kanbanproject2.user.User;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TaskAttachmentServiceTest {
    private static final Instant NOW = Instant.parse("2026-04-01T10:15:30Z");
    private static final byte[] CONTENT = "a small attachment".getBytes();

    private TaskAttachmentRepository attachments;
    private TaskRepository tasks;
    private BlobStore blobStore;
    private SimpleMeterRegistry meterRegistry;
    private BoardEventPublisher boardEvents;
    private TaskAttachmentService service;

    private TenancyFixtures.Tenant tenant;
    private User caller;
    private User stranger;
    private Task task;

    @BeforeEach
    void setUp() {
        attachments = mock(TaskAttachmentRepository.class);
        tasks = mock(TaskRepository.class);
        blobStore = mock(BlobStore.class);
        meterRegistry = new SimpleMeterRegistry();
        boardEvents = mock(BoardEventPublisher.class);

        when(blobStore.isConfigured()).thenReturn(true);
        when(attachments.save(any(TaskAttachment.class))).thenAnswer(call -> {
            TaskAttachment saved = call.getArgument(0);
            saved.setId(1L);
            return saved;
        });

        tenant = TenancyFixtures.tenant();
        caller = tenant.caller();
        stranger = TenancyFixtures.user(99);
        task = taskOn(tenant.board(), 42);
        when(tasks.findById(42)).thenReturn(Optional.of(task));

        service = serviceWith(properties(8, 500, 1_073_741_824L));
    }

    private static BlobStorageProperties properties(int maxConcurrentTransfers,
                                                     long maxAttachmentsPerBoard,
                                                     long maxTotalBytesPerBoard) {
        return properties(maxConcurrentTransfers, 1, maxAttachmentsPerBoard, maxTotalBytesPerBoard);
    }

    private static BlobStorageProperties properties(int maxConcurrentTransfers,
                                                     int replicaCountHint,
                                                     long maxAttachmentsPerBoard,
                                                     long maxTotalBytesPerBoard) {
        return new BlobStorageProperties("https://example.blob.core.windows.net", "",
                "task-attachments", "", maxConcurrentTransfers, replicaCountHint,
                maxAttachmentsPerBoard, maxTotalBytesPerBoard);
    }

    private TaskAttachmentService serviceWith(BlobStorageProperties storageProperties) {
        return new TaskAttachmentService(
                attachments,
                tasks,
                new TaskAttachmentMapper(),
                blobStore,
                new BlobRemoval(blobStore, Runnable::run),
                tenant.boardService(),
                boardEvents,
                storageProperties,
                TransactionOperations.withoutTransaction(),
                Clock.fixed(NOW, ZoneOffset.UTC),
                meterRegistry);
    }

    private static Task taskOn(Board board, int id) {
        var task = new Task();
        task.setId(id);
        task.setBoard(board);
        return task;
    }

    private static MultipartFile upload(String name, String type, byte[] content) {
        return new MockMultipartFile("file", name, type, content);
    }

    private TaskAttachment stored(Task owner, long id) {
        var attachment = new TaskAttachment();
        attachment.setId(id);
        attachment.setTask(owner);
        attachment.setBlobName("tasks/" + owner.getId() + "/blob-" + id);
        attachment.setFileName("notes.txt");
        attachment.setContentType("text/plain");
        attachment.setSizeBytes(CONTENT.length);
        attachment.setUploadedBy(owner.getBoard().getOwner());
        attachment.setUploadedAt(NOW);
        return attachment;
    }

    @Nested
    @DisplayName("uploading")
    class Uploading {

        @Test
        @DisplayName("streams the bytes to the store and records what it wrote")
        void storesAndRecords() {
            var dto = service.upload(caller, 42, upload("notes.txt", "text/plain", CONTENT));

            var name = ArgumentCaptor.forClass(String.class);
            var type = ArgumentCaptor.forClass(String.class);
            var length = ArgumentCaptor.forClass(Long.class);
            verify(blobStore).put(name.capture(), type.capture(), any(InputStream.class), length.capture());

            assertThat(name.getValue()).startsWith("tasks/42/");
            assertThat(type.getValue()).isEqualTo("text/plain");
            assertThat(length.getValue()).isEqualTo((long) CONTENT.length);

            assertThat(dto.fileName()).isEqualTo("notes.txt");
            assertThat(dto.contentType()).isEqualTo("text/plain");
            assertThat(dto.sizeBytes()).isEqualTo(CONTENT.length);
            assertThat(dto.taskId()).isEqualTo(42);
            assertThat(dto.uploadedById()).isEqualTo(caller.getId());
            assertThat(dto.uploadedAt()).isEqualTo(NOW);
            verify(boardEvents).attachmentsChanged(tenant.board());
        }

        @Test
        @DisplayName("the blob name carries nothing anybody typed")
        void blobNameIsOpaque() {
            service.upload(caller, 42, upload("quarterly report (final).pdf", "application/pdf", CONTENT));

            var name = ArgumentCaptor.forClass(String.class);
            verify(blobStore).put(name.capture(), anyString(), any(InputStream.class), anyLong());

            assertThat(name.getValue())
                    .as("a name a person chose has no business in a URL path on a shared account")
                    .doesNotContain("quarterly", "report", "final", ".pdf")
                    .matches("tasks/42/[0-9a-f-]{36}");
        }

        @Test
        @DisplayName("a content type with parameters is stored as the bare type")
        void normalisesContentType() {
            service.upload(caller, 42, upload("notes.txt", "TEXT/Plain; charset=utf-8", CONTENT));

            verify(blobStore).put(anyString(), eq("text/plain"), any(InputStream.class), anyLong());
        }

        @Test
        @DisplayName("an upload with no declared type is stored as octet-stream rather than guessed at")
        void defaultsAnAbsentContentType() {
            service.upload(caller, 42, upload("notes", null, CONTENT));

            verify(blobStore).put(anyString(), eq("application/octet-stream"),
                    any(InputStream.class), anyLong());
        }

        @ParameterizedTest
        @ValueSource(strings = {"not a type", "text", "*/*", "image/*"})
        @DisplayName("a declared type that is not one concrete media type is stored as octet-stream")
        void refusesAnUnusableContentType(String declared) {
            service.upload(caller, 42, upload("notes", declared, CONTENT));

            verify(blobStore).put(anyString(), eq("application/octet-stream"),
                    any(InputStream.class), anyLong());
        }

        @Test
        @DisplayName("an empty upload is refused before anything is written")
        void refusesAnEmptyFile() {
            assertThatThrownBy(() -> service.upload(caller, 42, upload("empty.txt", "text/plain", new byte[0])))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.INVALID_ATTACHMENT);

            verify(blobStore, never()).put(anyString(), anyString(), any(), anyLong());
            verify(attachments, never()).save(any());
        }

        @Test
        @DisplayName("a file over the limit is refused before anything is written")
        void refusesAnOversizeFile() {
            var tooBig = new MockMultipartFile("file", "big.bin", "application/octet-stream",
                    new byte[0]) {
                @Override
                public long getSize() {
                    return TaskAttachmentService.MAX_ATTACHMENT_SIZE + 1;
                }

                @Override
                public boolean isEmpty() {
                    return false;
                }
            };

            assertThatThrownBy(() -> service.upload(caller, 42, tooBig))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.ATTACHMENT_TOO_LARGE);

            verify(blobStore, never()).put(anyString(), anyString(), any(), anyLong());
        }

        @Test
        @DisplayName("a name with a traversal in it is refused")
        void refusesATraversal() {
            assertThatThrownBy(() -> service.upload(caller, 42,
                    upload("../../etc/passwd", "text/plain", CONTENT)))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.INVALID_ATTACHMENT);
        }

        @Test
        @DisplayName("a nameless upload is refused")
        void refusesAnUnnamedFile() {
            assertThatThrownBy(() -> service.upload(caller, 42, upload("", "text/plain", CONTENT)))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.INVALID_ATTACHMENT);
        }

        @Test
        @DisplayName("a name too long for the column is refused rather than truncated")
        void refusesAnOverlongName() {
            String name = "a".repeat(300) + ".txt";

            assertThatThrownBy(() -> service.upload(caller, 42, upload(name, "text/plain", CONTENT)))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.INVALID_ATTACHMENT);
        }

        @Test
        @DisplayName("with no storage account configured the upload is a 503 and not a row")
        void refusesWhenStorageIsOff() {
            when(blobStore.isConfigured()).thenReturn(false);

            assertThatThrownBy(() -> service.upload(caller, 42, upload("notes.txt", "text/plain", CONTENT)))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.ATTACHMENT_STORAGE_UNAVAILABLE);

            verify(attachments, never()).save(any());
        }

        @Test
        @DisplayName("a row that cannot be written takes its blob with it, since nothing else knows the blob exists")
        void removesTheBlobWhenTheRowIsNotWritten() {
            when(attachments.save(any(TaskAttachment.class))).thenThrow(new IllegalStateException("no row"));
            var blobName = ArgumentCaptor.forClass(String.class);

            assertThatThrownBy(() -> service.upload(caller, 42, upload("notes.txt", "text/plain", CONTENT)))
                    .isInstanceOf(IllegalStateException.class);

            verify(blobStore).put(blobName.capture(), anyString(), any(InputStream.class), anyLong());
            verify(blobStore).remove(blobName.getValue());
        }

        @Test
        @DisplayName("a task deleted while its file was in flight is a 404, and the blob is removed")
        void removesTheBlobWhenTheTaskWentAway() {
            when(tasks.findById(42)).thenReturn(Optional.of(task), Optional.empty());
            var blobName = ArgumentCaptor.forClass(String.class);

            assertThatThrownBy(() -> service.upload(caller, 42, upload("notes.txt", "text/plain", CONTENT)))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.TASK_NOT_FOUND);

            verify(blobStore).put(blobName.capture(), anyString(), any(InputStream.class), anyLong());
            verify(blobStore).remove(blobName.getValue());
            verify(attachments, never()).save(any());
        }

        @Test
        @DisplayName("a store that refuses the bytes leaves no row behind")
        void writesNoRowWhenTheStoreRefuses() {
            doThrow(new BlobStoreException("refused", new IllegalStateException()))
                    .when(blobStore).put(anyString(), anyString(), any(InputStream.class), anyLong());

            assertThatThrownBy(() -> service.upload(caller, 42, upload("notes.txt", "text/plain", CONTENT)))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.FILE_UPLOAD_FAILED);

            verify(attachments, never()).save(any());
        }

        @Test
        @DisplayName("a body that cannot be read is a server error, not a validation failure")
        void reportsAnUnreadableBody() {
            var unreadable = new MockMultipartFile("file", "notes.txt", "text/plain", CONTENT) {
                @Override
                public InputStream getInputStream() throws IOException {
                    throw new IOException("connection reset");
                }
            };

            assertThatThrownBy(() -> service.upload(caller, 42, unreadable))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.FILE_UPLOAD_FAILED);
        }

        @Test
        @DisplayName("a task on somebody else's board answers as a task that does not exist")
        void refusesAStranger() {
            assertThatThrownBy(() -> service.upload(stranger, 42, upload("notes.txt", "text/plain", CONTENT)))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.TASK_NOT_FOUND);

            verify(blobStore, never()).put(anyString(), anyString(), any(), anyLong());
        }

        @Test
        @DisplayName("a task that does not exist answers the same way")
        void refusesAnUnknownTask() {
            when(tasks.findById(4242)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.upload(caller, 4242, upload("notes.txt", "text/plain", CONTENT)))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.TASK_NOT_FOUND);
        }
    }

    @Nested
    @DisplayName("listing")
    class Listing {

        @Test
        @DisplayName("hands back what is on the task, and no blob names with it")
        void listsTheTasksAttachments() {
            when(attachments.findByTaskOrderByUploadedAtAscIdAsc(task))
                    .thenReturn(List.of(stored(task, 1L), stored(task, 2L)));

            var listed = service.list(caller, 42);

            assertThat(listed).hasSize(2);
            assertThat(listed.get(0).fileName()).isEqualTo("notes.txt");
            assertThat(listed.get(0).uploadedByName()).isEqualTo(caller.getName());
        }

        @Test
        @DisplayName("a stranger gets the task's 404, not an empty list")
        void refusesAStranger() {
            assertThatThrownBy(() -> service.list(stranger, 42))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.TASK_NOT_FOUND);
        }
    }

    @Nested
    @DisplayName("downloading")
    class Downloading {

        @BeforeEach
        void storeOne() {
            when(attachments.findById(1L)).thenReturn(Optional.of(stored(task, 1L)));
            when(blobStore.read(anyString())).thenReturn(new ByteArrayInputStream(CONTENT));
        }

        @Test
        @DisplayName("opens the stored blob and labels it with the name and type from the row")
        void opensTheBlob() {
            var content = service.content(caller, 42, 1L, null);

            verify(blobStore).read("tasks/42/blob-1");
            assertThat(content.fileName()).isEqualTo("notes.txt");
            assertThat(content.contentType()).isEqualTo("text/plain");
            assertThat(content.sizeBytes()).isEqualTo(CONTENT.length);
        }

        @Test
        @DisplayName("hands the stream back open, because reading it here would mean holding the file")
        void doesNotDrainTheStream() throws IOException {
            var content = service.content(caller, 42, 1L, null);

            assertThat(content.stream().readAllBytes()).isEqualTo(CONTENT);
        }

        @Test
        @DisplayName("an attachment on another task is not reachable by naming a task the caller owns")
        void refusesAnAttachmentFromAnotherTask() {
            var elsewhere = taskOn(tenant.board(), 43);
            when(attachments.findById(1L)).thenReturn(Optional.of(stored(elsewhere, 1L)));

            assertThatThrownBy(() -> service.content(caller, 42, 1L, null))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.ATTACHMENT_NOT_FOUND);
        }

        @Test
        @DisplayName("an unknown attachment id is a 404")
        void refusesAnUnknownAttachment() {
            when(attachments.findById(7L)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.content(caller, 42, 7L, null))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.ATTACHMENT_NOT_FOUND);
        }

        @Test
        @DisplayName("a store that cannot open the blob is a server error, not a truncated download")
        void reportsAStoreFailure() {
            when(blobStore.read(anyString()))
                    .thenThrow(new BlobStoreException("gone", new IllegalStateException()));

            assertThatThrownBy(() -> service.content(caller, 42, 1L, null))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.FILE_UPLOAD_FAILED);
        }

        @Test
        @DisplayName("a stranger gets the task 404 and the blob is never opened")
        void refusesAStranger() {
            assertThatThrownBy(() -> service.content(stranger, 42, 1L, null))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.TASK_NOT_FOUND);

            verify(blobStore, never()).read(anyString());
        }
    }

    @Nested
    @DisplayName("deleting")
    class Deleting {

        @Test
        @DisplayName("removes the row and then the blob")
        void removesBoth() {
            var attachment = stored(task, 1L);
            when(attachments.findById(1L)).thenReturn(Optional.of(attachment));

            service.delete(caller, 42, 1L);

            verify(attachments).delete(attachment);
            verify(blobStore).remove("tasks/42/blob-1");
            verify(boardEvents).attachmentsChanged(tenant.board());
        }

        @Test
        @DisplayName("a store that will not delete does not fail a delete that already happened")
        void survivesAFailedBlobRemoval() {
            var attachment = stored(task, 1L);
            when(attachments.findById(1L)).thenReturn(Optional.of(attachment));
            doThrow(new BlobStoreException("gone", new IllegalStateException()))
                    .when(blobStore).remove(anyString());

            service.delete(caller, 42, 1L);

            verify(attachments).delete(attachment);
        }

        @Test
        @DisplayName("a stranger cannot delete, and nothing is removed")
        void refusesAStranger() {
            when(attachments.findById(1L)).thenReturn(Optional.of(stored(task, 1L)));

            assertThatThrownBy(() -> service.delete(stranger, 42, 1L))
                    .isInstanceOf(GlobalException.class);

            verify(attachments, never()).delete(any());
            verify(blobStore, never()).remove(anyString());
        }
    }

    @Nested
    @DisplayName("a viewer")
    class Viewer {

        private final GlobalException readOnly = new GlobalException(ExceptionIdentifier.VIEWER_READ_ONLY);

        @BeforeEach
        void refuseWrites() {
            doThrow(readOnly).when(tenant.boardService()).requireWritable(any(User.class), any(Board.class));
        }

        @Test
        @DisplayName("cannot upload, and no blob is written")
        void cannotUpload() {
            var file = upload("notes.txt", "text/plain", CONTENT);

            assertThatThrownBy(() -> service.upload(caller, 42, file)).isSameAs(readOnly);

            verify(blobStore, never()).put(anyString(), anyString(), any(InputStream.class), anyLong());
            verify(attachments, never()).save(any());
            verifyNoInteractions(boardEvents);
        }

        @Test
        @DisplayName("cannot delete, and nothing is removed")
        void cannotDelete() {
            when(attachments.findById(1L)).thenReturn(Optional.of(stored(task, 1L)));

            assertThatThrownBy(() -> service.delete(caller, 42, 1L)).isSameAs(readOnly);

            verify(attachments, never()).delete(any());
            verify(blobStore, never()).remove(anyString());
            verifyNoInteractions(boardEvents);
        }

        @Test
        @DisplayName("can still list what is attached")
        void canList() {
            when(attachments.findByTaskOrderByUploadedAtAscIdAsc(task)).thenReturn(List.of(stored(task, 1L)));

            assertThat(service.list(caller, 42)).hasSize(1);
        }
    }

    @Nested
    @DisplayName("when the task itself is deleted")
    class Cascade {

        @Test
        @DisplayName("every row goes, and so does every blob")
        void removesEverything() {
            when(attachments.findByTaskIn(List.of(task))).thenReturn(List.of(stored(task, 1L), stored(task, 2L)));

            service.deleteAllFor(List.of(task));

            verify(attachments).deleteAll(any());
            verify(blobStore).remove("tasks/42/blob-1");
            verify(blobStore).remove("tasks/42/blob-2");
        }

        @Test
        @DisplayName("a task with no attachments touches nothing")
        void doesNothingWhenThereAreNone() {
            when(attachments.findByTaskIn(List.of(task))).thenReturn(List.of());

            service.deleteAllFor(List.of(task));

            verify(attachments, never()).deleteAll(any());
            verify(blobStore, never()).remove(anyString());
        }

        @Test
        @DisplayName("a board being deleted takes every attachment on every card, rows and blobs")
        void boardDeletionTakesEverything() {
            var other = taskOn(tenant.board(), 43);
            var tasksOnBoard = List.of(task, other);
            when(attachments.findByTaskIn(tasksOnBoard))
                    .thenReturn(List.of(stored(task, 1L), stored(other, 2L)));

            service.onBoardTasksDeleting(new BoardTasksDeleting(tenant.board(), tasksOnBoard));

            verify(attachments).deleteAll(any());
            verify(blobStore).remove("tasks/42/blob-1");
            verify(blobStore).remove("tasks/43/blob-2");
        }

        @Test
        @DisplayName("a board with no tasks does not ask")
        void emptyBoardDoesNotAsk() {
            service.onBoardTasksDeleting(new BoardTasksDeleting(tenant.board(), List.of()));

            verify(attachments, never()).findByTaskIn(any());
        }

        @Test
        @DisplayName("the listener is synchronous, not after-commit")
        void listenerRunsInTheTransaction() throws NoSuchMethodException {
            var listener = TaskAttachmentService.class
                    .getMethod("onBoardTasksDeleting", BoardTasksDeleting.class);

            assertThat(listener.isAnnotationPresent(org.springframework.context.event.EventListener.class)).isTrue();
            assertThat(listener.isAnnotationPresent(
                    org.springframework.transaction.event.TransactionalEventListener.class)).isFalse();
        }
    }

    @Nested
    @DisplayName("the concurrency cap")
    class ConcurrencyCap {

        @Test
        @DisplayName("a second upload is refused while the first is mid-stream, and only one blob is written")
        void refusesASecondUploadWhileOneIsStreaming() throws Exception {
            var singleSlot = serviceWith(properties(1, 500, 1_073_741_824L));

            CountDownLatch uploadStarted = new CountDownLatch(1);
            CountDownLatch releaseUpload = new CountDownLatch(1);
            doAnswer(invocation -> {
                uploadStarted.countDown();
                releaseUpload.await();
                return null;
            }).when(blobStore).put(anyString(), anyString(), any(InputStream.class), anyLong());

            Thread first = new Thread(() ->
                    singleSlot.upload(caller, 42, upload("a.txt", "text/plain", CONTENT)));
            first.start();
            assertThat(uploadStarted.await(5, TimeUnit.SECONDS))
                    .as("the first upload never reached the store")
                    .isTrue();

            assertThatThrownBy(() -> singleSlot.upload(caller, 42, upload("b.txt", "text/plain", CONTENT)))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.ATTACHMENT_TRANSFER_BUSY);
            assertThat(meterRegistry.get(TaskAttachmentService.TRANSFER_BUSY_COUNTER)
                    .tags("operation", "upload").counter().count())
                    .isEqualTo(1.0);

            releaseUpload.countDown();
            first.join(5000);

            verify(blobStore, times(1)).put(anyString(), anyString(), any(InputStream.class), anyLong());
        }

        @Test
        @DisplayName("a second upload succeeds once the first has released its permit")
        void allowsAnUploadAfterThePermitIsReleased() {
            var singleSlot = serviceWith(properties(1, 500, 1_073_741_824L));

            singleSlot.upload(caller, 42, upload("a.txt", "text/plain", CONTENT));
            singleSlot.upload(caller, 42, upload("b.txt", "text/plain", CONTENT));

            verify(blobStore, times(2)).put(anyString(), anyString(), any(InputStream.class), anyLong());
        }

        @Test
        @DisplayName("a download holds its permit until the stream is closed, not until content() returns")
        void releasesTheDownloadPermitOnlyWhenTheStreamCloses() throws IOException {
            var singleSlot = serviceWith(properties(1, 500, 1_073_741_824L));
            when(attachments.findById(1L)).thenReturn(Optional.of(stored(task, 1L)));
            when(blobStore.read(anyString()))
                    .thenReturn(new ByteArrayInputStream(CONTENT))
                    .thenReturn(new ByteArrayInputStream(CONTENT));

            var first = singleSlot.content(caller, 42, 1L, null);

            assertThatThrownBy(() -> singleSlot.content(caller, 42, 1L, null))
                    .as("content() returning is not the same as the download finishing")
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.ATTACHMENT_TRANSFER_BUSY);
            assertThat(meterRegistry.get(TaskAttachmentService.TRANSFER_BUSY_COUNTER)
                    .tags("operation", "download").counter().count())
                    .isEqualTo(1.0);

            first.stream().close();

            var second = singleSlot.content(caller, 42, 1L, null);
            assertThat(second.stream().readAllBytes())
                    .as("the permit freed by the first close() let this one through")
                    .isEqualTo(CONTENT);
        }

        @Test
        @DisplayName("a download that fails to open the blob releases its permit immediately")
        void releasesTheDownloadPermitWhenOpeningFails() throws IOException {
            var singleSlot = serviceWith(properties(1, 500, 1_073_741_824L));
            when(attachments.findById(1L)).thenReturn(Optional.of(stored(task, 1L)));
            when(blobStore.read(anyString()))
                    .thenThrow(new BlobStoreException("gone", new IllegalStateException()))
                    .thenReturn(new ByteArrayInputStream(CONTENT));

            assertThatThrownBy(() -> singleSlot.content(caller, 42, 1L, null))
                    .isInstanceOf(GlobalException.class);

            var content = singleSlot.content(caller, 42, 1L, null);
            assertThat(content.stream().readAllBytes()).isEqualTo(CONTENT);
        }

        @Test
        @DisplayName("the configured total is divided by the replica count hint, not applied per replica")
        void dividesTheConfiguredTotalByTheReplicaCountHint() throws Exception {
            var divided = serviceWith(properties(4, 4, 500, 1_073_741_824L));

            CountDownLatch uploadStarted = new CountDownLatch(1);
            CountDownLatch releaseUpload = new CountDownLatch(1);
            doAnswer(invocation -> {
                uploadStarted.countDown();
                releaseUpload.await();
                return null;
            }).when(blobStore).put(anyString(), anyString(), any(InputStream.class), anyLong());

            Thread first = new Thread(() ->
                    divided.upload(caller, 42, upload("a.txt", "text/plain", CONTENT)));
            first.start();
            assertThat(uploadStarted.await(5, TimeUnit.SECONDS))
                    .as("the first upload never reached the store")
                    .isTrue();

            assertThatThrownBy(() -> divided.upload(caller, 42, upload("b.txt", "text/plain", CONTENT)))
                    .as("4 / 4 replicas must leave exactly one permit per JVM")
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.ATTACHMENT_TRANSFER_BUSY);

            releaseUpload.countDown();
            first.join(5000);
        }

        @Test
        @DisplayName("a replica count hint higher than the configured total still leaves at least one permit")
        void neverDividesDownToZeroPermits() {
            var flooredAtOne = serviceWith(properties(1, 8, 500, 1_073_741_824L));

            flooredAtOne.upload(caller, 42, upload("a.txt", "text/plain", CONTENT));

            verify(blobStore, times(1)).put(anyString(), anyString(), any(InputStream.class), anyLong());
        }
    }

    @Nested
    @DisplayName("downloading a range")
    class Ranges {

        @BeforeEach
        void storeOne() {
            when(attachments.findById(1L)).thenReturn(Optional.of(stored(task, 1L)));
            when(blobStore.read(anyString(), anyLong(), anyLong()))
                    .thenReturn(new ByteArrayInputStream(CONTENT));
        }

        @Test
        @DisplayName("an open-ended range asks the store for the tail and reports it as partial")
        void resumesFromAnOffset() {
            var content = service.content(caller, 42, 1L, HttpRange.createByteRange(10));

            verify(blobStore).read("tasks/42/blob-1", 10, CONTENT.length - 10L);
            assertThat(content.partial()).isTrue();
            assertThat(content.rangeStart()).isEqualTo(10);
            assertThat(content.rangeLength()).isEqualTo(CONTENT.length - 10L);
            assertThat(content.sizeBytes())
                    .as("the whole size is still carried, because Content-Range has to name it")
                    .isEqualTo(CONTENT.length);
            assertThat(content.contentRange()).isEqualTo("bytes 10-17/18");
        }

        @Test
        @DisplayName("a closed range serves exactly the bytes between its two ends, inclusive")
        void servesAClosedRange() {
            var content = service.content(caller, 42, 1L, HttpRange.createByteRange(4, 8));

            verify(blobStore).read("tasks/42/blob-1", 4, 5);
            assertThat(content.contentRange()).isEqualTo("bytes 4-8/18");
        }

        @Test
        @DisplayName("a suffix range is resolved against the size on the row, which is why this is here")
        void resolvesASuffixRange() {
            var content = service.content(caller, 42, 1L, HttpRange.createSuffixRange(5));

            verify(blobStore).read("tasks/42/blob-1", CONTENT.length - 5L, 5);
            assertThat(content.contentRange()).isEqualTo("bytes 13-17/18");
        }

        @Test
        @DisplayName("an end past the file is clamped to it rather than refused")
        void clampsAnOverlongEnd() {
            var content = service.content(caller, 42, 1L, HttpRange.createByteRange(10, 9999));

            verify(blobStore).read("tasks/42/blob-1", 10, CONTENT.length - 10L);
            assertThat(content.contentRange()).isEqualTo("bytes 10-17/18");
        }

        @Test
        @DisplayName("a range that starts past the end is a 416 carrying the real length")
        void refusesAStartPastTheEnd() {
            assertThatThrownBy(() -> service.content(caller, 42, 1L, HttpRange.createByteRange(900)))
                    .isInstanceOf(UnsatisfiableRangeException.class)
                    .extracting(e -> ((UnsatisfiableRangeException) e).getTotalSizeBytes())
                    .as("the length is the whole point of the refusal - it is the fact the caller "
                            + "was wrong about")
                    .isEqualTo((long) CONTENT.length);
        }

        @Test
        @DisplayName("an empty suffix range is refused rather than served as nothing")
        void refusesAnEmptySuffixRange() {
            assertThatThrownBy(() -> service.content(caller, 42, 1L, HttpRange.createSuffixRange(0)))
                    .isInstanceOf(UnsatisfiableRangeException.class);
        }

        @Test
        @DisplayName("a range covering the whole file is still answered as a range")
        void answersAFullRangeAsPartial() {
            var content = service.content(caller, 42, 1L, HttpRange.createByteRange(0));

            assertThat(content.partial())
                    .as("the client asked with a Range, so it is told what it got")
                    .isTrue();
            assertThat(content.contentRange()).isEqualTo("bytes 0-17/18");
        }

        @Test
        @DisplayName("a refused range costs no transfer permit, because it never reached storage")
        void refusedRangesCostNoPermit() throws IOException {
            var singleSlot = serviceWith(properties(1, 500, 1_073_741_824L));

            assertThatThrownBy(() -> singleSlot.content(caller, 42, 1L, HttpRange.createByteRange(900)))
                    .isInstanceOf(UnsatisfiableRangeException.class);

            var content = singleSlot.content(caller, 42, 1L, HttpRange.createByteRange(0));
            assertThat(content.stream().readAllBytes()).isEqualTo(CONTENT);
            verify(blobStore, never()).read(anyString());
        }

        @Test
        @DisplayName("a stranger is refused before the range is even looked at")
        void refusesAStranger() {
            assertThatThrownBy(() -> service.content(stranger, 42, 1L, HttpRange.createByteRange(0)))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.TASK_NOT_FOUND);

            verify(blobStore, never()).read(anyString(), anyLong(), anyLong());
        }
    }

    @Nested
    @DisplayName("the board quota")
    class Quota {

        @Test
        @DisplayName("an upload is refused once the board already holds the maximum number of attachments")
        void refusesAtTheAttachmentCountLimit() {
            var capped = serviceWith(properties(8, 1, 1_073_741_824L));
            when(attachments.countByTaskBoard(tenant.board())).thenReturn(1L);

            assertThatThrownBy(() -> attemptUpload(capped))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.ATTACHMENT_QUOTA_EXCEEDED);

            verify(blobStore, never()).put(anyString(), anyString(), any(), anyLong());
        }

        @Test
        @DisplayName("an upload is allowed while the board is under the attachment count limit")
        void allowsUnderTheAttachmentCountLimit() {
            var capped = serviceWith(properties(8, 2, 1_073_741_824L));
            when(attachments.countByTaskBoard(tenant.board())).thenReturn(1L);

            capped.upload(caller, 42, upload("a.txt", "text/plain", CONTENT));

            verify(blobStore).put(anyString(), anyString(), any(), anyLong());
        }

        @Test
        @DisplayName("an upload that would push the board over its byte quota is refused before the blob is written")
        void refusesOverTheByteQuota() {
            var capped = serviceWith(properties(8, 500, CONTENT.length - 1L));
            when(attachments.totalSizeBytesByTaskBoard(tenant.board())).thenReturn(0L);

            assertThatThrownBy(() -> attemptUpload(capped))
                    .isInstanceOf(GlobalException.class)
                    .extracting(e -> ((GlobalException) e).getIdentifier())
                    .isEqualTo(ExceptionIdentifier.ATTACHMENT_QUOTA_EXCEEDED);

            verify(blobStore, never()).put(anyString(), anyString(), any(), anyLong());
        }

        @Test
        @DisplayName("an upload landing exactly on the byte quota is allowed")
        void allowsExactlyAtTheByteQuota() {
            var capped = serviceWith(properties(8, 500, (long) CONTENT.length));
            when(attachments.totalSizeBytesByTaskBoard(tenant.board())).thenReturn(0L);

            capped.upload(caller, 42, upload("a.txt", "text/plain", CONTENT));

            verify(blobStore).put(anyString(), anyString(), any(), anyLong());
        }

        private void attemptUpload(TaskAttachmentService capped) {
            capped.upload(caller, 42, upload("a.txt", "text/plain", CONTENT));
        }
    }

    @Test
    @DisplayName("the mapper answers null with null rather than a half-built row")
    void mapperHandlesNull() {
        assertThat(new TaskAttachmentMapper().apply(null)).isNull();
    }

    @Test
    @DisplayName("an attachment whose uploader is gone still maps")
    void mapperHandlesAMissingUploader() {
        var attachment = stored(task, 1L);
        attachment.setUploadedBy(null);

        var dto = new TaskAttachmentMapper().apply(attachment);

        assertThat(dto.uploadedById()).isNull();
        assertThat(dto.uploadedByName()).isNull();
        assertThat(dto.fileName()).isEqualTo("notes.txt");
    }

    @Test
    @DisplayName("the bytes are handed over as a stream, never read into an array first")
    void streamsTheBody() {
        var streamed = new MockMultipartFile("file", "notes.txt", "text/plain", CONTENT) {
            @Override
            public byte[] getBytes() {
                throw new AssertionError("the service read the whole body into memory");
            }

            @Override
            public InputStream getInputStream() {
                return new ByteArrayInputStream(CONTENT);
            }
        };

        service.upload(caller, 42, streamed);

        verify(blobStore).put(anyString(), anyString(), any(InputStream.class), eq((long) CONTENT.length));
    }
}

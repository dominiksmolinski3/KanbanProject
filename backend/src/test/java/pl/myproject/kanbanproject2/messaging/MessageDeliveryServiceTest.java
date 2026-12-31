package pl.myproject.kanbanproject2.messaging;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.data.domain.PageRequest;
import pl.myproject.kanbanproject2.board.BoardService;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.user.User;

import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static pl.myproject.kanbanproject2.messaging.MessagingFixtures.NOW;
import static pl.myproject.kanbanproject2.messaging.MessagingFixtures.conversation;
import static pl.myproject.kanbanproject2.messaging.MessagingFixtures.device;
import static pl.myproject.kanbanproject2.messaging.MessagingFixtures.identity;
import static pl.myproject.kanbanproject2.messaging.MessagingFixtures.member;
import static pl.myproject.kanbanproject2.messaging.MessagingFixtures.user;

class MessageDeliveryServiceTest {

    private ConversationAccess access;
    private ConversationLocks locks;
    private ConversationMemberRepository members;
    private MlsMessageRepository messages;
    private MlsWelcomeRepository welcomes;
    private CryptoDeviceRepository devices;
    private IdentityKeyRepository identities;
    private KeyLogRepository keyLog;
    private KeyPackageClaimer claimer;
    private KeyPackageRepository keyPackages;
    private ConversationDeviceRepository holders;
    private GroupRestarts restarts;
    private BoardService boards;
    private ConversationNotifier notifier;
    private PushQueue push;
    private MessageDeliveryService service;

    private final User ania = user(1, "Ania");
    private final User bartek = user(2, "Bartek");
    private final User celina = user(3, "Celina");
    private Conversation group;
    private ConversationMember me;
    private CryptoDevice myDevice;

    @BeforeEach
    void setUp() {
        access = mock(ConversationAccess.class);
        locks = mock(ConversationLocks.class);
        members = mock(ConversationMemberRepository.class);
        messages = mock(MlsMessageRepository.class);
        welcomes = mock(MlsWelcomeRepository.class);
        devices = mock(CryptoDeviceRepository.class);
        identities = mock(IdentityKeyRepository.class);
        keyLog = mock(KeyLogRepository.class);
        claimer = mock(KeyPackageClaimer.class);
        keyPackages = mock(KeyPackageRepository.class);
        holders = mock(ConversationDeviceRepository.class);
        restarts = mock(GroupRestarts.class);
        boards = mock(BoardService.class);
        notifier = mock(ConversationNotifier.class);
        push = mock(PushQueue.class);
        service = new MessageDeliveryService(access, mock(ConversationRepository.class), locks, members, messages,
                welcomes, devices, identities, keyLog, claimer, keyPackages, holders, restarts, boards, notifier,
                new MlsMessageMapper(), new WelcomeMapper(), new KeyLogEntryMapper(), push, Clock.fixed(NOW, ZoneOffset.UTC));

        group = conversation(5, ConversationKind.GROUP, ania);
        me = member(1, group, ania, MemberRole.ADMIN, MemberState.ACTIVE, NOW);
        ConversationMember other = member(2, group, bartek, MemberRole.MEMBER, MemberState.ACTIVE, NOW);
        myDevice = device(10, ania);
        when(access.requireMember(ania, 5L)).thenReturn(me);
        when(access.requireOwnDevice(ania, 10L)).thenReturn(myDevice);
        when(locks.lock(5L)).thenReturn(group);
        when(members.findAllIn(List.of(group))).thenReturn(List.of(me, other));
    }

    @Test
    @DisplayName("the first commit takes epoch 0, stores a welcome for each new device and tells everyone")
    void firstCommit() {
        CryptoDevice bartekDevice = device(20, bartek);
        when(devices.findLiveByIds(anyCollection())).thenReturn(List.of(bartekDevice));

        PostedDto posted = service.commit(ania, 5L, new CommitRequest(10L, 0L, new byte[]{1}, new byte[]{2}, List.of(20L)));

        assertThat(posted.seq()).isEqualTo(1L);
        assertThat(posted.epoch()).isEqualTo(1L);
        ArgumentCaptor<MlsMessage> stored = ArgumentCaptor.forClass(MlsMessage.class);
        verify(messages).save(stored.capture());
        assertThat(stored.getValue().getKind()).isEqualTo(MlsMessageKind.COMMIT);
        assertThat(stored.getValue().getEpoch()).isZero();
        assertThat(stored.getValue().getExpiresAt()).isEqualTo(NOW.plus(MessageDeliveryService.RETENTION));
        verify(welcomes).welcomeAll(List.of(20L), 5L, 1L, new byte[]{2}, NOW);
        verify(holders).recordAll(5L, List.of(10L, 20L));
        verify(notifier).notify(List.of(ania, bartek), new ConversationEvent(ConversationEventType.COMMIT, 5L, 1L, 1));
        verify(notifier).notify(List.of(bartek), new ConversationEvent(ConversationEventType.WELCOME, 5L, 1L, 1));
    }

    @Test
    @DisplayName("a commit that adds no device stores no welcome, and the committer still holds the group")
    void commitWithoutNewDevices() {
        service.commit(ania, 5L, new CommitRequest(10L, 0L, new byte[]{1}, null, null));

        verifyNoInteractions(welcomes);
        verify(holders).recordAll(5L, List.of(10L));
    }

    @Test
    @DisplayName("the first commit chooses the suite, and later commits and messages must come from that group")
    void firstCommitChoosesTheSuite() {
        service.commit(ania, 5L, new CommitRequest(10L, 0L, new byte[]{1}, null, null, 16));

        assertThat(group.getSuite()).isEqualTo(MlsSuite.X25519_ML_KEM_768);
        assertThatThrownBy(() -> service.commit(ania, 5L, new CommitRequest(10L, 1L, new byte[]{1}, null, null)))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.STALE_EPOCH);
        assertThatThrownBy(() -> service.post(ania, 5L, new MessageRequest(10L, 1L, new byte[]{1})))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.STALE_EPOCH);
        assertThat(service.post(ania, 5L, new MessageRequest(10L, 1L, new byte[]{1}, 16)).seq()).isEqualTo(2L);
        assertThat(service.commit(ania, 5L, new CommitRequest(10L, 1L, new byte[]{1}, null, null, 16)).epoch())
                .isEqualTo(2L);
    }

    @Test
    @DisplayName("a group that restarts keeps its suite: a weaker or unknown one is refused")
    void noStepBack() {
        service.commit(ania, 5L, new CommitRequest(10L, 0L, new byte[]{1}, null, null, 16));
        group.restart(new byte[]{9});

        assertThatThrownBy(() -> service.commit(ania, 5L, new CommitRequest(10L, 0L, new byte[]{1}, null, null)))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.STALE_EPOCH);
        assertThatThrownBy(() -> service.commit(ania, 5L, new CommitRequest(10L, 0L, new byte[]{1}, null, null, 99)))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.INVALID_CONVERSATION_REQUEST);
        assertThat(group.getSuite()).isEqualTo(MlsSuite.X25519_ML_KEM_768);
        assertThat(group.getEpoch()).isZero();
    }

    private CommitRequest replacing(long epoch, int suite) {
        return new CommitRequest(10L, 0L, new byte[]{1}, new byte[]{2}, List.of(20L), suite,
                new ReplacedGroup(epoch, new byte[]{7}));
    }

    @Test
    @DisplayName("a founding commit on a stronger suite takes the place of the group everyone was in")
    void replacesTheGroup() {
        CryptoDevice bartekDevice = device(20, bartek);
        when(devices.findLiveByIds(anyCollection())).thenReturn(List.of(bartekDevice));
        when(devices.findAllOf(List.of(ania, bartek))).thenReturn(List.of(myDevice, bartekDevice));
        group.take(MlsMessageKind.COMMIT, NOW);
        group.take(MlsMessageKind.COMMIT, NOW);

        PostedDto posted = service.commit(ania, 5L, replacing(2L, 16));

        assertThat(posted.seq()).isEqualTo(3L);
        assertThat(posted.epoch()).isEqualTo(1L);
        assertThat(group.getSuite()).isEqualTo(MlsSuite.X25519_ML_KEM_768);
        assertThat(group.getGroupId()).containsExactly(7);
        InOrder order = inOrder(holders);
        order.verify(holders).forgetAll(5L);
        order.verify(holders).recordAll(5L, List.of(10L, 20L));
    }

    @Test
    @DisplayName("a group stays when it moved on, waits for a commit, gains nothing, or a device would be left behind")
    void keepsTheGroup() {
        CryptoDevice bartekDevice = device(20, bartek);
        when(devices.findLiveByIds(anyCollection())).thenReturn(List.of(bartekDevice));
        when(devices.findAllOf(List.of(ania, bartek))).thenReturn(List.of(myDevice, bartekDevice));
        group.take(MlsMessageKind.COMMIT, NOW);

        assertRefused(replacing(2L, 16));
        assertRefused(replacing(1L, 1));
        group.requireCommit();
        assertRefused(replacing(1L, 16));
        group.take(MlsMessageKind.COMMIT, NOW);
        when(devices.findAllOf(List.of(ania, bartek))).thenReturn(List.of(myDevice, bartekDevice, device(21, bartek)));
        assertRefused(replacing(2L, 16));

        assertThat(group.getSuite()).isEqualTo(MlsSuite.X25519);
        assertThat(group.getEpoch()).isEqualTo(2L);
        verify(messages, never()).save(any());
    }

    private void assertRefused(CommitRequest request) {
        assertThatThrownBy(() -> service.commit(ania, 5L, request))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.STALE_EPOCH);
    }

    @Test
    @DisplayName("a commit for an epoch that has passed is refused")
    void staleCommit() {
        group.take(MlsMessageKind.COMMIT, NOW);

        assertThatThrownBy(() -> service.commit(ania, 5L, new CommitRequest(10L, 0L, new byte[]{1}, null, null)))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.STALE_EPOCH);
        verify(messages, never()).save(any());
    }

    @Test
    @DisplayName("a welcome for a device outside the conversation, or without its body, is refused")
    void welcomeRules() {
        when(devices.findLiveByIds(anyCollection())).thenReturn(List.of(device(30, celina)));

        assertThatThrownBy(() -> service.commit(ania, 5L, new CommitRequest(10L, 0L, new byte[]{1}, new byte[]{2}, List.of(30L))))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.CRYPTO_DEVICE_NOT_FOUND);
        assertThatThrownBy(() -> service.commit(ania, 5L, new CommitRequest(10L, 0L, new byte[]{1}, null, List.of(30L))))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.INVALID_CONVERSATION_REQUEST);
    }

    @Test
    @DisplayName("a conversation with a timer stores each message only until then, and never past the retention")
    void disappearingMessages() {
        group.take(MlsMessageKind.COMMIT, NOW);

        group.disappearAfter(3600);
        service.post(ania, 5L, new MessageRequest(10L, 1L, new byte[]{1}));
        group.disappearAfter(0);
        service.post(ania, 5L, new MessageRequest(10L, 1L, new byte[]{2}));
        Conversation untouched = conversation(6, ConversationKind.GROUP, ania);
        untouched.disappearAfter(Integer.MAX_VALUE);

        ArgumentCaptor<MlsMessage> stored = ArgumentCaptor.forClass(MlsMessage.class);
        verify(messages, org.mockito.Mockito.times(2)).save(stored.capture());
        assertThat(stored.getAllValues().get(0).getExpiresAt()).isEqualTo(NOW.plusSeconds(3600));
        assertThat(stored.getAllValues().get(1).getExpiresAt()).isEqualTo(NOW.plus(MessageDeliveryService.RETENTION));
        assertThat(MessageDeliveryService.expiry(untouched, NOW)).isEqualTo(NOW.plus(MessageDeliveryService.RETENTION));
    }

    @Test
    @DisplayName("a message goes out at the current epoch, accepts a request by replying and counts as read by its sender")
    void post() {
        group.take(MlsMessageKind.COMMIT, NOW);
        ConversationMember requested = member(3, group, celina, MemberRole.MEMBER, MemberState.REQUEST, NOW);
        CryptoDevice celinaDevice = device(30, celina);
        when(access.requireMember(celina, 5L)).thenReturn(requested);
        when(access.requireOwnDevice(celina, 30L)).thenReturn(celinaDevice);

        PostedDto posted = service.post(celina, 5L, new MessageRequest(30L, 1L, new byte[]{9}));

        assertThat(posted.seq()).isEqualTo(2L);
        assertThat(requested.getState()).isEqualTo(MemberState.ACTIVE);
        assertThat(requested.getReadSeq()).isEqualTo(2L);
        assertThat(group.getLastActivityAt()).isEqualTo(NOW);
        verify(notifier).notify(List.of(ania, bartek), new ConversationEvent(ConversationEventType.MESSAGE, 5L, 2L, 3));
    }

    @Test
    @DisplayName("a post to a board channel is a write to the board, so a viewer is refused before anything is stored")
    void boardChannelPostIsABoardWrite() {
        Conversation channel = conversation(6, ConversationKind.BOARD, null);
        org.springframework.test.util.ReflectionTestUtils.setField(channel, "boardId", 4);
        channel.take(MlsMessageKind.COMMIT, NOW);
        ConversationMember viewer = member(5, channel, celina, MemberRole.VIEWER, MemberState.ACTIVE, NOW);
        when(access.requireMember(celina, 6L)).thenReturn(viewer);
        when(access.requireOwnDevice(celina, 30L)).thenReturn(device(30, celina));
        when(locks.lock(6L)).thenReturn(channel);
        when(boards.requireWritable(celina, 4)).thenThrow(new GlobalException(ExceptionIdentifier.VIEWER_READ_ONLY));

        assertThatThrownBy(() -> service.post(celina, 6L, new MessageRequest(30L, 1L, new byte[]{9})))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.VIEWER_READ_ONLY);

        verify(messages, never()).save(any());
        verify(notifier, never()).notify(anyList(), any());
        assertThat(channel.getLastSeq()).isEqualTo(1L);
    }

    @Test
    @DisplayName("an editor posts to a board channel like anyone else, after the board agrees")
    void boardChannelPostByAnEditor() {
        Conversation channel = conversation(6, ConversationKind.BOARD, null);
        org.springframework.test.util.ReflectionTestUtils.setField(channel, "boardId", 4);
        channel.take(MlsMessageKind.COMMIT, NOW);
        ConversationMember editor = member(5, channel, celina, MemberRole.MEMBER, MemberState.ACTIVE, NOW);
        when(access.requireMember(celina, 6L)).thenReturn(editor);
        when(access.requireOwnDevice(celina, 30L)).thenReturn(device(30, celina));
        when(locks.lock(6L)).thenReturn(channel);
        when(members.findAllIn(List.of(channel))).thenReturn(List.of(editor));

        PostedDto posted = service.post(celina, 6L, new MessageRequest(30L, 1L, new byte[]{9}));

        assertThat(posted.seq()).isEqualTo(2L);
        verify(boards).requireWritable(celina, 4);
    }

    @Test
    @DisplayName("a message waits while the epoch is wrong or a member change still needs a commit")
    void postRefusals() {
        assertThatThrownBy(() -> service.post(ania, 5L, new MessageRequest(10L, 1L, new byte[]{9})))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.STALE_EPOCH);
        group.requireCommit();
        assertThatThrownBy(() -> service.post(ania, 5L, new MessageRequest(10L, 0L, new byte[]{9})))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.STALE_EPOCH);
        assertThatThrownBy(() -> service.post(ania, 5L,
                new MessageRequest(10L, 0L, new byte[MessageDeliveryService.MAX_MESSAGE_BYTES + 1])))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.MESSAGE_TOO_LARGE);
    }

    @Test
    @DisplayName("messages are read from where the member joined, 25 at a time unless asked, never more than 100")
    void paging() {
        ConversationMember late = member(4, group, celina, MemberRole.MEMBER, MemberState.ACTIVE, NOW);
        group.take(MlsMessageKind.COMMIT, NOW);
        when(access.requireMember(celina, 5L)).thenReturn(late);
        MlsMessage stored = new MlsMessage(group, 1, 0, MlsMessageKind.COMMIT, myDevice, new byte[]{1}, NOW, NOW);
        when(messages.findAfter(eq(group), eq(0L), eq(PageRequest.of(0, 25)))).thenReturn(List.of(stored));

        assertThat(service.messages(ania, 5L, null, null)).singleElement()
                .satisfies(message -> {
                    assertThat(message.senderId()).isEqualTo(1);
                    assertThat(message.senderDeviceId()).isEqualTo(10L);
                });
        service.messages(celina, 5L, 0L, 100);
        verify(messages).findAfter(group, 0L, PageRequest.of(0, 100));
        assertThatThrownBy(() -> service.messages(ania, 5L, 0L, 101))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.INVALID_CONVERSATION_REQUEST);
        assertThatThrownBy(() -> service.messages(ania, 5L, -1L, 10))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.INVALID_CONVERSATION_REQUEST);
    }

    @Test
    @DisplayName("key packages are claimed only for live devices of members, one each")
    void claim() {
        CryptoDevice bartekDevice = device(20, bartek);
        CryptoDevice outsider = device(30, celina);
        CryptoDevice emptied = device(21, bartek);
        when(devices.findLiveByIds(anyCollection())).thenReturn(List.of(bartekDevice, outsider, emptied));
        when(claimer.claim(List.of(20L, 21L), MlsSuite.X25519)).thenReturn(Map.of(20L, new byte[]{7}));

        assertThat(service.claim(ania, 5L, new ClaimRequest(List.of(20L, 30L, 21L))))
                .extracting(ClaimedKeyPackageDto::deviceId).containsExactly(20L);
        verify(claimer).claim(List.of(20L, 21L), MlsSuite.X25519);
    }

    @Test
    @DisplayName("the directory lists every member with their identity and devices, revoked ones marked")
    void directory() {
        CryptoDevice live = device(20, bartek);
        CryptoDevice revoked = device(21, bartek);
        revoked.revokeAt(NOW);
        when(identities.findAllById(anyIterable())).thenReturn(List.of(identity(bartek)));
        when(devices.findAllOf(anyList())).thenReturn(List.of(live, revoked));

        List<DirectoryEntryDto> directory = service.directory(ania, 5L);

        assertThat(directory).extracting(DirectoryEntryDto::userId).containsExactly(1, 2);
        assertThat(directory.get(0).identityKey()).isNull();
        assertThat(directory.get(1).devices()).extracting(DirectoryDeviceDto::revoked).containsExactly(false, true);
    }

    @Test
    @DisplayName("welcomes are a device's own, and dropping one names the device")
    void welcomes() {
        MlsWelcomeRepository.WaitingWelcome waiting = mock(MlsWelcomeRepository.WaitingWelcome.class);
        when(waiting.getId()).thenReturn(8L);
        when(waiting.getConversationId()).thenReturn(5L);
        when(waiting.getSeq()).thenReturn(3L);
        when(waiting.getBody()).thenReturn(new byte[]{4});
        when(welcomes.findFor(myDevice, List.of(1, 16))).thenReturn(List.of(waiting));

        assertThat(service.welcomes(ania, 10L, List.of(1, 16))).singleElement().usingRecursiveComparison()
                .isEqualTo(new WelcomeDto(8L, 5L, 3L, new byte[]{4}));
        service.dropWelcome(ania, 10L, 8L, false);

        verify(welcomes).deleteForDevice(8L, myDevice);
        verifyNoInteractions(holders, restarts);
    }

    @Test
    @DisplayName("a device that could not join from a welcome stops holding the group, which may restart it")
    void rejectedWelcome() {
        when(welcomes.findConversationId(8L, myDevice)).thenReturn(Optional.of(5L));

        service.dropWelcome(ania, 10L, 8L, true);

        InOrder order = inOrder(welcomes, holders, restarts);
        order.verify(welcomes).deleteForDevice(8L, myDevice);
        order.verify(holders).forget(5L, 10L);
        order.verify(restarts).restartOrphans(List.of(5L));
    }

    @Test
    @DisplayName("rejecting a welcome keeps the holder when another one waits, and does nothing for one already gone")
    void rejectedWelcomeThatChangesNothing() {
        when(welcomes.findConversationId(8L, myDevice)).thenReturn(Optional.of(5L));
        when(welcomes.isWaiting(myDevice, 5L)).thenReturn(true);

        service.dropWelcome(ania, 10L, 8L, true);
        service.dropWelcome(ania, 10L, 9L, true);

        verifyNoInteractions(holders, restarts);
    }

    @Test
    @DisplayName("a key log is visible to its owner, to people sharing a conversation or a board, and to nobody else")
    void keyLog() {
        when(members.shareAConversation(1, 2)).thenReturn(true);
        when(boards.shareABoard(ania, 4)).thenReturn(true);

        service.keyLog(ania, 1, null);
        service.keyLog(ania, 2, 5L);
        service.keyLog(ania, 4, 0L);

        verify(keyLog).findAfter(2, 5L, PageRequest.of(0, MessageDeliveryService.MAX_PAGE));
        assertThatThrownBy(() -> service.keyLog(ania, 9, null))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.USER_NOT_FOUND);
    }
}

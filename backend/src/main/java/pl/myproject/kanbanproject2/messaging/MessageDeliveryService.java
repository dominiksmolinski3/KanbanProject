package pl.myproject.kanbanproject2.messaging;

import jakarta.transaction.Transactional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import pl.myproject.kanbanproject2.board.BoardService;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.user.User;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Slf4j
@Service
public class MessageDeliveryService {

    public static final int MAX_HANDSHAKE_BYTES = 1024 * 1024;

    public static final int MAX_MESSAGE_BYTES = 64 * 1024;

    public static final int MAX_CLAIM = 300;

    static final int DEFAULT_PAGE = 25;

    static final int MAX_PAGE = 100;

    static final Duration RETENTION = CryptoDeviceSweep.UNUSED;

    private final ConversationAccess access;
    private final ConversationRepository conversations;
    private final ConversationLocks locks;
    private final ConversationMemberRepository members;
    private final MlsMessageRepository messages;
    private final MlsWelcomeRepository welcomes;
    private final CryptoDeviceRepository devices;
    private final IdentityKeyRepository identities;
    private final KeyLogRepository keyLog;
    private final KeyPackageClaimer claimer;
    private final KeyPackageRepository keyPackages;
    private final ConversationDeviceRepository holders;
    private final GroupRestarts restarts;
    private final BoardService boards;
    private final ConversationNotifier notifier;
    private final MlsMessageMapper messageMapper;
    private final WelcomeMapper welcomeMapper;
    private final KeyLogEntryMapper keyLogMapper;
    private final PushQueue push;
    private final Clock clock;

    @Autowired
    public MessageDeliveryService(ConversationAccess access, ConversationRepository conversations,
                                  ConversationLocks locks,
                                  ConversationMemberRepository members, MlsMessageRepository messages,
                                  MlsWelcomeRepository welcomes, CryptoDeviceRepository devices,
                                  IdentityKeyRepository identities, KeyLogRepository keyLog,
                                  KeyPackageClaimer claimer, KeyPackageRepository keyPackages,
                                  ConversationDeviceRepository holders,
                                  GroupRestarts restarts, BoardService boards, ConversationNotifier notifier,
                                  MlsMessageMapper messageMapper, WelcomeMapper welcomeMapper,
                                  KeyLogEntryMapper keyLogMapper, PushQueue push) {
        this(access, conversations, locks, members, messages, welcomes, devices, identities, keyLog, claimer,
                keyPackages, holders, restarts, boards, notifier, messageMapper, welcomeMapper, keyLogMapper, push, Clock.systemUTC());
    }

    MessageDeliveryService(ConversationAccess access, ConversationRepository conversations,
                           ConversationLocks locks, ConversationMemberRepository members, MlsMessageRepository messages,
                           MlsWelcomeRepository welcomes, CryptoDeviceRepository devices,
                           IdentityKeyRepository identities, KeyLogRepository keyLog, KeyPackageClaimer claimer,
                           KeyPackageRepository keyPackages, ConversationDeviceRepository holders, GroupRestarts restarts, BoardService boards,
                           ConversationNotifier notifier, MlsMessageMapper messageMapper,
                           WelcomeMapper welcomeMapper, KeyLogEntryMapper keyLogMapper, PushQueue push, Clock clock) {
        this.access = access;
        this.conversations = conversations;
        this.locks = locks;
        this.members = members;
        this.messages = messages;
        this.welcomes = welcomes;
        this.devices = devices;
        this.identities = identities;
        this.keyLog = keyLog;
        this.claimer = claimer;
        this.keyPackages = keyPackages;
        this.holders = holders;
        this.restarts = restarts;
        this.boards = boards;
        this.notifier = notifier;
        this.messageMapper = messageMapper;
        this.welcomeMapper = welcomeMapper;
        this.keyLogMapper = keyLogMapper;
        this.push = push;
        this.clock = clock;
    }

    @Transactional
    public List<DirectoryEntryDto> directory(User caller, Long conversationId) {
        ConversationMember me = access.requireMember(caller, conversationId);
        List<User> people = members.findAllIn(List.of(me.getConversation())).stream()
                .map(ConversationMember::getUser)
                .toList();
        Map<Integer, IdentityKey> identityKeys = identities.findAllById(people.stream().map(User::getId).toList())
                .stream()
                .collect(Collectors.toMap(IdentityKey::getUserId, identity -> identity));
        List<CryptoDevice> all = devices.findAllOf(people);
        Map<Long, List<Integer>> suites = all.isEmpty() ? Map.of() : keyPackages.findClaimableSuites(all).stream()
                .collect(Collectors.groupingBy(KeyPackageRepository.DeviceSuite::getDeviceId,
                        Collectors.mapping(KeyPackageRepository.DeviceSuite::getSuite, Collectors.toList())));
        Map<Integer, List<DirectoryDeviceDto>> byUser = new LinkedHashMap<>();
        for (CryptoDevice device : all) {
            byUser.computeIfAbsent(device.getUser().getId(), id -> new ArrayList<>())
                    .add(new DirectoryDeviceDto(device.getId(), device.getSignatureKey(), device.getCredential(),
                            device.getIdentitySignature(), device.getRevokedAt() != null,
                            device.getIdentitySignatureMlDsa(),
                            suites.getOrDefault(device.getId(), List.of())));
        }
        return people.stream()
                .map(person -> {
                    IdentityKey identity = identityKeys.get(person.getId());
                    List<DirectoryDeviceDto> listed = byUser.getOrDefault(person.getId(), List.of());
                    return identity == null
                            ? new DirectoryEntryDto(person.getId(), null, listed)
                            : new DirectoryEntryDto(person.getId(), identity.getPublicKey(), listed,
                                    identity.getPublicKeyMlDsa(), identity.getBindingSignature(),
                                    identity.getBindingSignatureMlDsa());
                })
                .toList();
    }

    @Transactional
    public List<ClaimedKeyPackageDto> claim(User caller, Long conversationId, ClaimRequest request) {
        ConversationMember me = access.requireMember(caller, conversationId);
        Set<Integer> memberIds = memberIds(me.getConversation());
        List<CryptoDevice> theirs = devices.findLiveByIds(new LinkedHashSet<>(request.deviceIds())).stream()
                .filter(device -> memberIds.contains(device.getUser().getId()))
                .toList();
        Map<Long, byte[]> packages = claimer.claim(theirs.stream().map(CryptoDevice::getId).toList(),
                MlsSuite.of(request.suite()));
        List<ClaimedKeyPackageDto> claimed = new ArrayList<>();
        for (CryptoDevice device : theirs) {
            byte[] data = packages.get(device.getId());
            if (data == null) {
                log.warn("Messaging device {} has no key package left to claim", device.getId());
            } else {
                claimed.add(new ClaimedKeyPackageDto(device.getId(), device.getUser().getId(), data));
            }
        }
        return claimed;
    }

    @Transactional
    public PostedDto commit(User caller, Long conversationId, CommitRequest request) {
        ConversationMember me = access.requireMember(caller, conversationId);
        CryptoDevice sender = access.requireOwnDevice(caller, request.deviceId());
        Conversation conversation = locks.lock(conversationId);
        MlsSuite suite = MlsSuite.of(request.suite());
        if (request.replaces() != null) {
            replaceGroup(conversation, sender, request, suite);
        }
        if (conversation.getEpoch() != request.epoch() || !conversation.accepts(suite)) {
            throw staleEpoch();
        }
        List<CryptoDevice> welcomed = welcomedDevices(conversation, request);
        Instant now = clock.instant();
        conversation.use(suite);
        long seq = conversation.take(MlsMessageKind.COMMIT, now);
        conversations.save(conversation);
        messages.save(new MlsMessage(conversation, seq, request.epoch(), MlsMessageKind.COMMIT, sender, request.body(),
                now, now.plus(RETENTION)));
        List<Long> welcomedIds = welcomed.stream().map(CryptoDevice::getId).toList();
        holders.recordAll(conversationId, Stream.concat(Stream.of(sender.getId()), welcomedIds.stream()).toList());
        if (!welcomed.isEmpty()) {
            welcomes.welcomeAll(welcomedIds, conversationId, seq, request.welcome(), now);
        }
        List<User> everyone = everyone(conversation);
        notifier.notify(everyone,
                new ConversationEvent(ConversationEventType.COMMIT, conversationId, seq, caller.getId()));
        if (!welcomed.isEmpty()) {
            Map<Integer, User> owners = new LinkedHashMap<>();
            welcomed.forEach(device -> owners.putIfAbsent(device.getUser().getId(), device.getUser()));
            notifier.notify(List.copyOf(owners.values()),
                    new ConversationEvent(ConversationEventType.WELCOME, conversationId, seq, caller.getId()));
        }
        log.debug("Account {} committed epoch {} of conversation {} as seq {}", me.getUser().getId(), request.epoch(),
                conversationId, seq);
        return new PostedDto(seq, conversation.getEpoch(), now);
    }

    @Transactional
    public PostedDto post(User caller, Long conversationId, MessageRequest request) {
        ConversationMember me = access.requireMember(caller, conversationId);
        if (me.getConversation().getBoardId() != null) {
            boards.requireWritable(caller, me.getConversation().getBoardId());
        }
        CryptoDevice sender = access.requireOwnDevice(caller, request.deviceId());
        if (request.body().length > MAX_MESSAGE_BYTES) {
            throw new GlobalException(ExceptionIdentifier.MESSAGE_TOO_LARGE,
                    "A message can be at most " + MAX_MESSAGE_BYTES / 1024 + " KB");
        }
        Conversation conversation = locks.lock(conversationId);
        if (conversation.isNeedsCommit() || conversation.getEpoch() != request.epoch()
                || !conversation.accepts(MlsSuite.of(request.suite()))) {
            throw staleEpoch();
        }
        Instant now = clock.instant();
        long seq = conversation.take(MlsMessageKind.APPLICATION, now);
        conversations.save(conversation);
        messages.save(new MlsMessage(conversation, seq, request.epoch(), MlsMessageKind.APPLICATION, sender,
                request.body(), now, expiry(conversation, now)));
        if (me.getState() == MemberState.REQUEST) {
            me.accept();
        }
        me.readUpTo(seq);
        members.save(me);
        List<ConversationMember> roster = members.findAllIn(List.of(conversation));
        notifier.notify(roster.stream().map(ConversationMember::getUser).toList(),
                new ConversationEvent(ConversationEventType.MESSAGE, conversationId, seq, caller.getId()));
        push.messagePosted(conversation, seq, caller.getId(), roster);
        return new PostedDto(seq, conversation.getEpoch(), now);
    }

    @Transactional
    public List<MlsMessageDto> messages(User caller, Long conversationId, Long after, Integer size) {
        ConversationMember me = access.requireMember(caller, conversationId);
        int pageSize = size == null ? DEFAULT_PAGE : size;
        if (pageSize < 1 || pageSize > MAX_PAGE || (after != null && after < 0)) {
            throw new GlobalException(ExceptionIdentifier.INVALID_CONVERSATION_REQUEST,
                    "Between 1 and " + MAX_PAGE + " messages can be read at once");
        }
        long from = Math.max(after == null ? 0 : after, me.getJoinedSeq() - 1);
        return messages.findAfter(me.getConversation(), from, PageRequest.of(0, pageSize)).stream()
                .map(messageMapper)
                .toList();
    }

    @Transactional
    public List<WelcomeDto> welcomes(User caller, Long deviceId, List<Integer> suites) {
        access.requireEnabled();
        CryptoDevice device = access.requireOwnDevice(caller, deviceId);
        return welcomes.findFor(device, suites).stream().map(welcomeMapper).toList();
    }

    @Transactional
    public void dropWelcome(User caller, Long deviceId, Long welcomeId, boolean rejected) {
        access.requireEnabled();
        CryptoDevice device = access.requireOwnDevice(caller, deviceId);
        Long conversationId = rejected
                ? welcomes.findConversationId(welcomeId, device).orElse(null)
                : null;
        welcomes.deleteForDevice(welcomeId, device);
        if (conversationId != null && !welcomes.isWaiting(device, conversationId)) {
            holders.forget(conversationId, deviceId);
            restarts.restartOrphans(List.of(conversationId));
        }
    }

    @Transactional
    public List<KeyLogEntryDto> keyLog(User caller, Integer userId, Long after) {
        access.requireEnabled();
        boolean visible = caller.getId().equals(userId)
                || members.shareAConversation(caller.getId(), userId)
                || boards.shareABoard(caller, userId);
        if (!visible) {
            throw new GlobalException(ExceptionIdentifier.USER_NOT_FOUND, "User not found");
        }
        return keyLog.findAfter(userId, after == null ? 0 : after, PageRequest.of(0, MAX_PAGE)).stream()
                .map(keyLogMapper)
                .toList();
    }

    private void replaceGroup(Conversation conversation, CryptoDevice sender, CommitRequest request, MlsSuite suite) {
        if (conversation.isNeedsCommit() || conversation.getEpoch() != request.replaces().epoch()
                || suite.compareTo(conversation.getSuite()) <= 0 || !reachesEveryDevice(conversation, sender, request)) {
            throw staleEpoch();
        }
        log.info("Moving conversation {} from suite {} to {}", conversation.getId(), conversation.getSuite(), suite);
        conversation.restart(request.replaces().groupId());
        holders.forgetAll(conversation.getId());
    }

    private boolean reachesEveryDevice(Conversation conversation, CryptoDevice sender, CommitRequest request) {
        Set<Long> reached = new HashSet<>(request.welcomeDeviceIds() == null ? List.of() : request.welcomeDeviceIds());
        reached.add(sender.getId());
        return devices.findAllOf(everyone(conversation)).stream()
                .filter(device -> device.getRevokedAt() == null)
                .allMatch(device -> reached.contains(device.getId()));
    }

    private List<CryptoDevice> welcomedDevices(Conversation conversation, CommitRequest request) {
        List<Long> ids = request.welcomeDeviceIds() == null ? List.of() : request.welcomeDeviceIds();
        if (ids.isEmpty()) {
            return List.of();
        }
        if (request.welcome() == null || request.welcome().length == 0) {
            throw new GlobalException(ExceptionIdentifier.INVALID_CONVERSATION_REQUEST,
                    "The welcome for the new devices is missing");
        }
        Set<Integer> memberIds = memberIds(conversation);
        Map<Long, CryptoDevice> live = devices.findLiveByIds(new LinkedHashSet<>(ids)).stream()
                .filter(device -> memberIds.contains(device.getUser().getId()))
                .collect(Collectors.toMap(CryptoDevice::getId, Function.identity()));
        if (live.size() != new LinkedHashSet<>(ids).size()) {
            throw new GlobalException(ExceptionIdentifier.CRYPTO_DEVICE_NOT_FOUND,
                    "One of the devices is no longer in this conversation");
        }
        return List.copyOf(live.values());
    }

    private Set<Integer> memberIds(Conversation conversation) {
        return members.findAllIn(List.of(conversation)).stream()
                .map(member -> member.getUser().getId())
                .collect(Collectors.toSet());
    }

    private List<User> everyone(Conversation conversation) {
        return members.findAllIn(List.of(conversation)).stream().map(ConversationMember::getUser).toList();
    }

    static Instant expiry(Conversation conversation, Instant now) {
        Instant retention = now.plus(RETENTION);
        Integer seconds = conversation.getDisappearAfterSeconds();
        if (seconds == null) {
            return retention;
        }
        Instant sooner = now.plusSeconds(seconds);
        return sooner.isBefore(retention) ? sooner : retention;
    }

    private static GlobalException staleEpoch() {
        return new GlobalException(ExceptionIdentifier.STALE_EPOCH,
                "The conversation changed meanwhile; fetch the new messages");
    }
}

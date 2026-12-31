package pl.myproject.kanbanproject2.database;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;
import pl.myproject.kanbanproject2.board.BoardService;
import pl.myproject.kanbanproject2.config.security.ratelimit.AuthRateLimiter;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.messaging.AddMembersRequest;
import pl.myproject.kanbanproject2.messaging.ClaimRequest;
import pl.myproject.kanbanproject2.messaging.ClaimedKeyPackageDto;
import pl.myproject.kanbanproject2.messaging.CommitRequest;
import pl.myproject.kanbanproject2.messaging.ConversationAccess;
import pl.myproject.kanbanproject2.messaging.ConversationAccounts;
import pl.myproject.kanbanproject2.messaging.ConversationDto;
import pl.myproject.kanbanproject2.messaging.ConversationDeviceRepository;
import pl.myproject.kanbanproject2.messaging.ConversationEvent;
import pl.myproject.kanbanproject2.messaging.ConversationKind;
import pl.myproject.kanbanproject2.messaging.ConversationLocks;
import pl.myproject.kanbanproject2.messaging.ConversationMapper;
import pl.myproject.kanbanproject2.messaging.ConversationMemberRepository;
import pl.myproject.kanbanproject2.messaging.ConversationNotifier;
import pl.myproject.kanbanproject2.messaging.ConversationRepository;
import pl.myproject.kanbanproject2.messaging.ConversationService;
import pl.myproject.kanbanproject2.messaging.CreateConversationRequest;
import pl.myproject.kanbanproject2.messaging.CryptoDevice;
import pl.myproject.kanbanproject2.messaging.CryptoDeviceRepository;
import pl.myproject.kanbanproject2.messaging.GroupRestarts;
import pl.myproject.kanbanproject2.messaging.IdentityKey;
import pl.myproject.kanbanproject2.messaging.IdentityKeyRepository;
import pl.myproject.kanbanproject2.messaging.KeyDirectory;
import pl.myproject.kanbanproject2.messaging.KeyLogEntryMapper;
import pl.myproject.kanbanproject2.messaging.KeyLogRepository;
import pl.myproject.kanbanproject2.messaging.KeyPackage;
import pl.myproject.kanbanproject2.messaging.KeyPackageClaimer;
import pl.myproject.kanbanproject2.messaging.KeyPackageRepository;
import pl.myproject.kanbanproject2.messaging.MessageDeliveryService;
import pl.myproject.kanbanproject2.messaging.MessageRequest;
import pl.myproject.kanbanproject2.messaging.PushQueue;
import pl.myproject.kanbanproject2.messaging.MessagingProperties;
import pl.myproject.kanbanproject2.messaging.MlsMessageMapper;
import pl.myproject.kanbanproject2.messaging.MlsMessageRepository;
import pl.myproject.kanbanproject2.messaging.MlsWelcomePrune;
import pl.myproject.kanbanproject2.messaging.MlsSuite;
import pl.myproject.kanbanproject2.messaging.ReplacedGroup;
import pl.myproject.kanbanproject2.messaging.MlsWelcomeRepository;
import pl.myproject.kanbanproject2.messaging.PostedDto;
import pl.myproject.kanbanproject2.messaging.ReadRequest;
import pl.myproject.kanbanproject2.messaging.UserBlockRepository;
import pl.myproject.kanbanproject2.messaging.WelcomeDto;
import pl.myproject.kanbanproject2.messaging.WelcomeMapper;
import pl.myproject.kanbanproject2.user.User;
import pl.myproject.kanbanproject2.task.TaskRepository;
import pl.myproject.kanbanproject2.user.UserMapper;
import pl.myproject.kanbanproject2.user.UserRepository;
import pl.myproject.kanbanproject2.user.UserService;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringJUnitConfig({DatabaseTestConfiguration.class, ConversationsDatabaseTest.Beans.class})
class ConversationsDatabaseTest {

    private static final int RACERS = 8;
    private static final byte LAST_RESORT = 99;

    @Configuration
    static class Beans {
        @Bean
        MessagingProperties messagingProperties() {
            return new MessagingProperties(true, "");
        }

        @Bean
        SimpMessagingTemplate messagingTemplate() {
            return mock(SimpMessagingTemplate.class);
        }

        @Bean
        ConversationNotifier conversationNotifier(SimpMessagingTemplate messagingTemplate) {
            return new ConversationNotifier(messagingTemplate);
        }

        @Bean
        ConversationAccess conversationAccess(MessagingProperties properties, ConversationMemberRepository members,
                                              CryptoDeviceRepository devices) {
            return new ConversationAccess(properties, members, devices);
        }

        @Bean
        ConversationLocks conversationLocks() {
            return new ConversationLocks();
        }

        @Bean
        KeyPackageClaimer keyPackageClaimer(KeyPackageRepository keyPackages) {
            return new KeyPackageClaimer(keyPackages);
        }

        @Bean
        BoardService boardService() {
            return mock(BoardService.class);
        }

        @Bean
        MlsWelcomePrune welcomePrune(MlsWelcomeRepository welcomes) {
            return new MlsWelcomePrune(welcomes);
        }

        @Bean
        GroupRestarts groupRestarts(ConversationRepository conversations, ConversationDeviceRepository holders,
                                    ConversationMemberRepository members, ConversationLocks locks,
                                    ConversationNotifier notifier) {
            return new GroupRestarts(conversations, holders, members, locks, notifier);
        }

        @Bean
        KeyDirectory keyDirectory(KeyLogRepository log, IdentityKeyRepository identities, MlsWelcomeRepository welcomes,
                                  ConversationRepository conversations, ConversationMemberRepository members,
                                  ConversationNotifier notifier, GroupRestarts restarts) {
            return new KeyDirectory(log, identities, welcomes, conversations, members, notifier, restarts);
        }

        @Bean
        MessageDeliveryService messageDeliveryService(ConversationAccess access, ConversationRepository conversations,
                                                      ConversationLocks locks, ConversationMemberRepository members,
                                                      MlsMessageRepository messages, MlsWelcomeRepository welcomes,
                                                      CryptoDeviceRepository devices, IdentityKeyRepository identities,
                                                      KeyLogRepository keyLog, KeyPackageClaimer claimer,
                                                      KeyPackageRepository keyPackages,
                                                      ConversationDeviceRepository holders, GroupRestarts restarts,
                                                      BoardService boards, ConversationNotifier notifier) {
            return new MessageDeliveryService(access, conversations, locks, members, messages, welcomes, devices,
                    identities, keyLog, claimer, keyPackages, holders, restarts, boards, notifier, new MlsMessageMapper(), new WelcomeMapper(),
                    new KeyLogEntryMapper(), org.mockito.Mockito.mock(PushQueue.class));
        }

        @Bean
        ConversationAccounts conversationAccounts(ConversationService conversations) {
            return new ConversationAccounts(conversations);
        }

        @Bean
        UserService userService(UserRepository users, TaskRepository tasks, BoardService boards,
                                ApplicationEventPublisher events) {
            return new UserService(users, new UserMapper(), tasks, boards, events);
        }

        @Bean
        ConversationService conversationService(ConversationAccess access, ConversationRepository conversations,
                                                ConversationLocks locks, ConversationMemberRepository members,
                                                MlsMessageRepository messages, UserBlockRepository blocks,
                                                IdentityKeyRepository identities, CryptoDeviceRepository devices,
                                                UserRepository users, BoardService boards,
                                                ConversationNotifier notifier, GroupRestarts restarts) {
            return new ConversationService(access, conversations, locks, members, messages, blocks, identities,
                    devices, users, boards, notifier, new ConversationMapper(), mock(AuthRateLimiter.class), restarts);
        }
    }

    @Autowired
    private ConversationService conversations;

    @Autowired
    private MessageDeliveryService delivery;

    @Autowired
    private MlsWelcomePrune welcomePrune;

    @Autowired
    private KeyDirectory keyDirectory;

    @Autowired
    private UserService userService;

    @Autowired
    private BoardService boards;

    @Autowired
    private SimpMessagingTemplate messagingTemplate;

    @Autowired
    private UserRepository users;

    @Autowired
    private IdentityKeyRepository identities;

    @Autowired
    private CryptoDeviceRepository devices;

    @Autowired
    private KeyPackageRepository keyPackages;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private record Person(User user, CryptoDevice device) {
    }

    private Person person(String name) {
        return transactions.execute(status -> {
            var user = new User(name, "conversations-" + UUID.randomUUID() + "@example.test", "hashed");
            user.setEnabled(true);
            User saved = users.save(user);
            identities.save(new IdentityKey(saved, random(32), null, Instant.now()));
            CryptoDevice device = devices.save(new CryptoDevice(saved, UUID.randomUUID(), random(32),
                    ("u" + saved.getId() + "." + "0".repeat(32)).getBytes(), random(64), "test", Instant.now()));
            return new Person(saved, device);
        });
    }

    private static byte[] random(int length) {
        var bytes = new byte[length];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }

    @BeforeEach
    void everyoneSharesABoard() {
        when(boards.peersAmong(any(), anyCollection()))
                .thenAnswer(call -> new HashSet<>(call.<Collection<Integer>>getArgument(1)));
    }

    private ConversationDto group(Person creator, Person... others) {
        return conversations.create(creator.user(), new CreateConversationRequest(ConversationKind.GROUP,
                Arrays.stream(others).map(other -> other.user().getId()).toList(), null, null)).conversation();
    }

    private static <T> List<Future<T>> race(int racers, Callable<T> work) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(racers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> results = new ArrayList<>();
        for (int i = 0; i < racers; i++) {
            results.add(pool.submit(() -> {
                start.await();
                return work.call();
            }));
        }
        start.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
        return results;
    }

    @Test
    @DisplayName("commits racing for one epoch: exactly one is accepted and every other is told the epoch moved on")
    void oneCommitPerEpoch() throws Exception {
        Person ania = person("Ania");
        Person bartek = person("Bartek");
        ConversationDto conversation = group(ania, bartek);

        List<Future<PostedDto>> results = race(RACERS, () -> {
            try {
                return delivery.commit(ania.user(), conversation.id(),
                        new CommitRequest(ania.device().getId(), 0L, random(64), null, null));
            } catch (GlobalException refused) {
                assertThat(refused.getIdentifier()).isEqualTo(ExceptionIdentifier.STALE_EPOCH);
                return null;
            }
        });

        long accepted = 0;
        for (Future<PostedDto> result : results) {
            if (result.get() != null) accepted++;
        }
        assertThat(accepted).isEqualTo(1);
        assertThat(jdbc.queryForObject("select epoch from conversations where id = ?", Long.class, conversation.id()))
                .isEqualTo(1L);
        assertThat(jdbc.queryForObject("select count(*) from mls_messages where conversation_id = ? and kind = 'COMMIT'",
                Integer.class, conversation.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("claims racing for the same devices' key packages never hand out a one-time package twice")
    void claimsSkipLockedPackages() throws Exception {
        Person ania = person("Ania");
        Person bartek = person("Bartek");
        Person celina = person("Celina");
        ConversationDto conversation = group(ania, bartek, celina);
        for (Person person : List.of(bartek, celina)) {
            givePackages(person, 0, 1, 2, 3, 4);
            giveLastResort(person);
        }

        List<Future<List<ClaimedKeyPackageDto>>> results = race(RACERS, () -> claim(ania, conversation, bartek, celina));

        for (Person person : List.of(bartek, celina)) {
            List<Byte> handedOut = new ArrayList<>();
            for (Future<List<ClaimedKeyPackageDto>> result : results) {
                result.get().stream().filter(claimed -> claimed.deviceId().equals(person.device().getId()))
                        .forEach(claimed -> handedOut.add(claimed.keyPackage()[0]));
            }
            List<Byte> oneTime = handedOut.stream().filter(value -> value != LAST_RESORT).toList();
            assertThat(handedOut).hasSize(RACERS);
            assertThat(new HashSet<>(oneTime)).hasSize(oneTime.size()).hasSize(5);
            assertThat(packagesOf(person)).containsExactly(LAST_RESORT);
        }
    }

    @Test
    @DisplayName("each device claimed gives its own oldest one-time package, or its last-resort one, which it keeps")
    void eachDeviceGivesOnePackage() {
        Person ania = person("Ania");
        Person stocked = person("Stocked");
        Person usedUp = person("Used up");
        Person empty = person("Empty");
        Person bystander = person("Bystander");
        ConversationDto conversation = group(ania, stocked, usedUp, empty, bystander);
        giveLastResort(stocked);
        givePackages(stocked, 1, 2, 3);
        giveLastResort(usedUp);
        givePackages(bystander, 4);

        List<ClaimedKeyPackageDto> claimed = claim(ania, conversation, stocked, usedUp, empty);

        assertThat(claimed).extracting(ClaimedKeyPackageDto::deviceId, ClaimedKeyPackageDto::userId,
                each -> each.keyPackage()[0]).containsExactlyInAnyOrder(
                tuple(stocked.device().getId(), stocked.user().getId(), (byte) 1),
                tuple(usedUp.device().getId(), usedUp.user().getId(), LAST_RESORT));
        assertThat(packagesOf(stocked)).containsExactly(LAST_RESORT, (byte) 2, (byte) 3);
        assertThat(packagesOf(usedUp)).containsExactly(LAST_RESORT);
        assertThat(packagesOf(bystander)).containsExactly((byte) 4);
    }

    @Test
    @DisplayName("claiming from many devices costs no more statements than claiming from a few")
    void claimsAreMadeTogether() {
        Person ania = person("Ania");
        Person[] few = people(4);
        Person[] many = people(12);
        for (Person[] devices : List.of(few, many)) {
            for (int i = 0; i < devices.length; i++) {
                giveLastResort(devices[i]);
                if (i % 2 == 0) givePackages(devices[i], 1);
            }
        }
        ConversationDto small = group(ania, few);
        ConversationDto large = group(ania, many);

        assertThat(statementsOf(() -> claim(ania, large, many))).isEqualTo(statementsOf(() -> claim(ania, small, few)));
    }

    private void givePackages(Person person, int... contents) {
        transactions.executeWithoutResult(status -> {
            for (int content : contents) {
                keyPackages.save(new KeyPackage(person.device(), random(32), new byte[]{(byte) content}, false,
                        MlsSuite.X25519, Instant.now()));
            }
        });
    }

    private void giveLastResort(Person person) {
        transactions.executeWithoutResult(status ->
                keyPackages.save(new KeyPackage(person.device(), random(32), new byte[]{LAST_RESORT}, true,
                        MlsSuite.X25519, Instant.now())));
    }

    private List<Byte> packagesOf(Person person) {
        return jdbc.query("select data from key_packages where device_id = ? order by id",
                (row, number) -> row.getBytes(1)[0], person.device().getId());
    }

    private List<ClaimedKeyPackageDto> claim(Person claimer, ConversationDto conversation, Person... from) {
        return delivery.claim(claimer.user(), conversation.id(),
                new ClaimRequest(Arrays.stream(from).map(person -> person.device().getId()).toList()));
    }

    @Test
    @DisplayName("unread counts only other people's messages after the read position, and paging reads from the join")
    void unreadAndPaging() {
        Person ania = person("Ania");
        Person bartek = person("Bartek");
        ConversationDto conversation = group(ania, bartek);
        delivery.commit(ania.user(), conversation.id(), new CommitRequest(ania.device().getId(), 0L, random(8), null, null));
        delivery.post(bartek.user(), conversation.id(), new MessageRequest(bartek.device().getId(), 1L, random(8)));
        delivery.post(ania.user(), conversation.id(), new MessageRequest(ania.device().getId(), 1L, random(8)));
        delivery.post(ania.user(), conversation.id(), new MessageRequest(ania.device().getId(), 1L, random(8)));

        assertThat(conversations.get(bartek.user(), conversation.id()).unread()).isEqualTo(2);
        assertThat(conversations.get(ania.user(), conversation.id()).unread()).isZero();
        conversations.markRead(bartek.user(), conversation.id(), new ReadRequest(4L));
        assertThat(conversations.list(bartek.user())).singleElement().satisfies(listed -> assertThat(listed.unread()).isZero());

        Person celina = person("Celina");
        conversations.addMembers(ania.user(), conversation.id(),
                new AddMembersRequest(List.of(celina.user().getId())));
        assertThat(delivery.messages(celina.user(), conversation.id(), 0L, 100)).isEmpty();
        assertThat(delivery.messages(bartek.user(), conversation.id(), 1L, 2)).extracting(message -> message.seq())
                .containsExactly(2L, 3L);
    }

    @Test
    @DisplayName("starting a group and adding people looks everyone up together, so each extra person costs only their own row")
    void peopleAreLookedUpTogether() {
        Person ania = person("Ania");
        Person[] few = people(2);
        Person[] many = people(12);

        assertThat(statementsOf(() -> group(ania, many)) - statementsOf(() -> group(ania, few))).isEqualTo(10);

        Person bartek = person("Bartek");
        ConversationDto gainsMany = group(ania, bartek);
        ConversationDto gainsFew = group(ania, bartek);
        assertThat(statementsOf(() -> add(ania, gainsMany, many)) - statementsOf(() -> add(ania, gainsFew, few)))
                .isEqualTo(10);
        assertThat(conversations.get(ania.user(), gainsMany.id()).members()).hasSize(14);
    }

    private Person[] people(int count) {
        return IntStream.range(0, count).mapToObj(i -> person("Person " + i)).toArray(Person[]::new);
    }

    private void add(Person admin, ConversationDto conversation, Person... joining) {
        conversations.addMembers(admin.user(), conversation.id(),
                new AddMembersRequest(Arrays.stream(joining).map(each -> each.user().getId()).toList()));
    }

    private long statementsOf(Runnable work) {
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        work.run();
        return statistics.getPrepareStatementCount();
    }

    @Test
    @DisplayName("a receipt goes to the authors of the messages it passed, not to the whole group")
    void receiptsGoToTheAuthors() {
        Person ania = person("Ania");
        Person bartek = person("Bartek");
        Person celina = person("Celina");
        Person darek = person("Darek");
        ConversationDto conversation = group(ania, bartek, celina, darek);
        delivery.commit(ania.user(), conversation.id(), new CommitRequest(ania.device().getId(), 0L, random(8), null, null));
        delivery.post(ania.user(), conversation.id(), new MessageRequest(ania.device().getId(), 1L, random(8)));
        delivery.post(ania.user(), conversation.id(), new MessageRequest(ania.device().getId(), 1L, random(8)));
        delivery.post(bartek.user(), conversation.id(), new MessageRequest(bartek.device().getId(), 1L, random(8)));

        assertThat(toldWhen(() -> conversations.markRead(darek.user(), conversation.id(), new ReadRequest(1L))))
                .as("only the commit was passed, and nobody sees a receipt on that")
                .containsExactly(darek.user().getUsername());
        assertThat(toldWhen(() -> conversations.markRead(darek.user(), conversation.id(), new ReadRequest(2L))))
                .containsExactlyInAnyOrder(ania.user().getUsername(), darek.user().getUsername());
        assertThat(toldWhen(() -> conversations.markDelivered(darek.user(), conversation.id(), new ReadRequest(3L))))
                .containsExactly(ania.user().getUsername());
        assertThat(toldWhen(() -> conversations.markDelivered(darek.user(), conversation.id(), new ReadRequest(4L))))
                .as("Ania already heard about hers")
                .containsExactly(bartek.user().getUsername());
        assertThat(toldWhen(() -> conversations.markRead(darek.user(), conversation.id(), new ReadRequest(4L))))
                .as("read is told from the last read position, however far delivery already got")
                .containsExactlyInAnyOrder(ania.user().getUsername(), bartek.user().getUsername(),
                        darek.user().getUsername());

        conversations.removeMember(ania.user(), conversation.id(), bartek.user().getId());
        assertThat(toldWhen(() -> conversations.markRead(celina.user(), conversation.id(), new ReadRequest(4L))))
                .as("someone who left hears nothing more, even about their own messages")
                .containsExactlyInAnyOrder(ania.user().getUsername(), celina.user().getUsername());
    }

    private List<String> toldWhen(Runnable receipt) {
        clearInvocations(messagingTemplate);
        receipt.run();
        ArgumentCaptor<String> told = ArgumentCaptor.forClass(String.class);
        verify(messagingTemplate, atLeast(0))
                .convertAndSendToUser(told.capture(), eq(ConversationNotifier.QUEUE), any(ConversationEvent.class));
        return told.getAllValues();
    }

    @Test
    @DisplayName("a deleted account leaves its groups with a new admin, restarting any only it held, and takes its direct conversations")
    void accountDeletion() {
        Person ania = person("Ania");
        Person bartek = person("Bartek");
        ConversationDto direct = conversations.create(ania.user(),
                new CreateConversationRequest(ConversationKind.DIRECT, List.of(bartek.user().getId()), null, null))
                .conversation();
        ConversationDto group = group(ania, bartek);
        delivery.commit(ania.user(), group.id(), new CommitRequest(ania.device().getId(), 0L, random(8), null, null));

        userService.deleteUser(ania.user().getId());

        assertThat(jdbc.queryForObject("select count(*) from conversations where id = ?", Integer.class, direct.id())).isZero();
        assertThat(jdbc.queryForObject("select role from conversation_members where conversation_id = ?", String.class,
                group.id())).isEqualTo("ADMIN");
        assertThat(jdbc.queryForObject("select epoch from conversations where id = ?", Long.class, group.id()))
                .as("only the deleted account's device held the group, so it starts again for the members left")
                .isZero();
        assertThat(jdbc.queryForObject("select sender_id from mls_messages where conversation_id = ?", Integer.class,
                group.id())).isNull();
    }

    @Test
    @DisplayName("the key log chains each account's entries and asks every conversation the account is in for a commit")
    void keyLogChains() {
        Person ania = person("Ania");
        Person bartek = person("Bartek");
        ConversationDto conversation = group(ania, bartek);
        delivery.commit(ania.user(), conversation.id(), new CommitRequest(ania.device().getId(), 0L, random(8), null, null));

        transactions.executeWithoutResult(status -> {
            keyDirectory.identityChanged(bartek.user(), random(32), Instant.now());
            keyDirectory.deviceAdded(devices.findById(bartek.device().getId()).orElseThrow(), Instant.now());
        });

        List<byte[][]> links = jdbc.query("select prev_hash, entry_hash from key_log where user_id = ? order by id",
                (row, index) -> new byte[][]{row.getBytes(1), row.getBytes(2)}, bartek.user().getId());
        assertThat(links).hasSize(2);
        assertThat(links.get(0)[0]).isNull();
        assertThat(links.get(1)[0]).isEqualTo(links.get(0)[1]);
        assertThat(delivery.keyLog(ania.user(), bartek.user().getId(), null)).hasSize(2);
        assertThat(jdbc.queryForObject("select needs_commit from conversations where id = ?", Boolean.class,
                conversation.id())).isTrue();
    }

    @Test
    @DisplayName("every device a commit adds gets the welcome and holds the group from then on, once however often it is added")
    void addedDevicesAreWelcomed() {
        Person ania = person("Ania");
        Person bartek = person("Bartek");
        Person celina = person("Celina");
        Person waiting = person("Waiting");
        ConversationDto conversation = group(ania, bartek, celina, waiting);
        byte[] first = random(8);
        byte[] second = random(8);

        commit(ania, conversation, 0, first, bartek, celina);
        commit(ania, conversation, 1, second, bartek);

        assertThat(welcomesOf(bartek)).extracting(WelcomeDto::conversationId, WelcomeDto::seq, WelcomeDto::body)
                .containsExactly(tuple(conversation.id(), 1L, first), tuple(conversation.id(), 2L, second));
        assertThat(welcomesOf(celina)).extracting(WelcomeDto::conversationId, WelcomeDto::seq, WelcomeDto::body)
                .containsExactly(tuple(conversation.id(), 1L, first));
        assertThat(welcomesOf(waiting)).isEmpty();
        assertThat(jdbc.queryForList("select device_id from conversation_devices where conversation_id = ?", Long.class,
                conversation.id())).containsExactlyInAnyOrder(ania.device().getId(), bartek.device().getId(),
                celina.device().getId());
    }

    @Test
    @DisplayName("a commit that adds many devices costs no more statements than one that adds a few")
    void devicesAreWelcomedTogether() {
        Person ania = person("Ania");
        Person[] few = people(2);
        Person[] many = people(12);
        ConversationDto small = group(ania, few);
        ConversationDto large = group(ania, many);

        assertThat(statementsOf(() -> commit(ania, large, 0, random(8), many)))
                .isEqualTo(statementsOf(() -> commit(ania, small, 0, random(8), few)));
    }

    @Test
    @DisplayName("a welcome is stored once for all its devices, stays while one of them waits, and goes when none does")
    void aWelcomeIsStoredOnce() {
        Person ania = person("Ania");
        Person joining = person("Joining");
        Person revoked = person("Revoked");
        Person leaving = person("Leaving");
        ConversationDto conversation = group(ania, joining, revoked, leaving);
        byte[] welcome = random(8);
        commit(ania, conversation, 0, welcome, joining, revoked, leaving);
        assertThat(storedWelcomes(conversation)).isEqualTo(1);

        delivery.dropWelcome(joining.user(), joining.device().getId(), welcomesOf(joining).getFirst().id(), false);
        revoke(revoked.device());
        welcomePrune.prune();
        assertThat(welcomesOf(leaving)).as("one device still waits for it")
                .extracting(WelcomeDto::body).containsExactly(welcome);

        userService.deleteUser(leaving.user().getId());
        welcomePrune.prune();
        assertThat(storedWelcomes(conversation)).isZero();
    }

    @Test
    @DisplayName("a deleted conversation takes its waiting welcomes with it")
    void welcomesGoWithTheirConversation() {
        Person ania = person("Ania");
        Person bartek = person("Bartek");
        ConversationDto conversation = group(ania, bartek);
        commit(ania, conversation, 0, random(8), bartek);

        jdbc.update("delete from conversations where id = ?", conversation.id());

        assertThat(storedWelcomes(conversation)).isZero();
        assertThat(welcomesOf(bartek)).isEmpty();
    }

    private int storedWelcomes(ConversationDto conversation) {
        return jdbc.queryForObject("select count(*) from mls_welcome_bodies where conversation_id = ?", Integer.class,
                conversation.id());
    }

    private void commit(Person committer, ConversationDto conversation, long epoch, byte[] welcome, Person... added) {
        delivery.commit(committer.user(), conversation.id(), new CommitRequest(committer.device().getId(), epoch,
                random(8), welcome, Arrays.stream(added).map(person -> person.device().getId()).toList()));
    }

    private List<WelcomeDto> welcomesOf(Person person) {
        return welcomesOf(person, 1, 16);
    }

    private List<WelcomeDto> welcomesOf(Person person, Integer... suites) {
        return delivery.welcomes(person.user(), person.device().getId(), List.of(suites));
    }

    @Test
    @DisplayName("a hybrid group takes hybrid packages only, and a client that cannot read it never sees its welcome")
    void hybridGroup() {
        Person ania = person("Ania");
        Person bartek = person("Bartek");
        ConversationDto conversation = group(ania, bartek);
        givePackages(bartek, 1);
        giveLastResort(bartek);
        assertThat(suitesOf(bartek, conversation)).containsExactly(1);
        transactions.executeWithoutResult(status -> {
            keyPackages.save(new KeyPackage(bartek.device(), random(32), new byte[]{50}, false,
                    MlsSuite.X25519_ML_KEM_768, Instant.now()));
            keyPackages.save(new KeyPackage(bartek.device(), random(32), new byte[]{51}, true,
                    MlsSuite.X25519_ML_KEM_768, Instant.now()));
        });
        assertThat(suitesOf(bartek, conversation)).containsExactly(1, 16);

        ClaimRequest hybrid = new ClaimRequest(List.of(bartek.device().getId()), 16);
        assertThat(delivery.claim(ania.user(), conversation.id(), hybrid).getFirst().keyPackage()).containsExactly(50);
        assertThat(delivery.claim(ania.user(), conversation.id(), hybrid).getFirst().keyPackage()).containsExactly(51);
        assertThat(claim(ania, conversation, bartek).getFirst().keyPackage()).containsExactly(1);

        delivery.commit(ania.user(), conversation.id(), new CommitRequest(ania.device().getId(), 0L, random(8),
                random(8), List.of(bartek.device().getId()), 16));
        assertThat(conversations.get(ania.user(), conversation.id()).suite()).isEqualTo(16);
        assertThat(welcomesOf(bartek, 1)).isEmpty();
        assertThat(welcomesOf(bartek, 1, 16)).hasSize(1);
    }

    @Test
    @DisplayName("a conversation moves to the hybrid suite in one commit, and both groups stay readable in order")
    void movesToTheHybridSuite() {
        Person ania = person("Ania");
        Person bartek = person("Bartek");
        ConversationDto conversation = group(ania, bartek);
        List<Long> toBartek = List.of(bartek.device().getId());
        delivery.commit(ania.user(), conversation.id(),
                new CommitRequest(ania.device().getId(), 0L, new byte[]{1}, random(8), toBartek));
        delivery.post(bartek.user(), conversation.id(), new MessageRequest(bartek.device().getId(), 1L, new byte[]{2}));
        byte[] newGroup = random(16);

        delivery.commit(ania.user(), conversation.id(), new CommitRequest(ania.device().getId(), 0L, new byte[]{3},
                random(8), toBartek, 16, new ReplacedGroup(1L, newGroup)));

        ConversationDto moved = conversations.get(bartek.user(), conversation.id());
        assertThat(moved.suite()).isEqualTo(16);
        assertThat(moved.epoch()).isEqualTo(1L);
        assertThat(moved.groupId()).isEqualTo(newGroup);
        assertThat(delivery.messages(bartek.user(), conversation.id(), 0L, 100)).extracting(message -> message.body()[0])
                .containsExactly((byte) 1, (byte) 2, (byte) 3);
        assertThat(welcomesOf(bartek, 1, 16)).hasSize(2);
        assertThatThrownBy(() -> delivery.post(bartek.user(), conversation.id(),
                new MessageRequest(bartek.device().getId(), 1L, new byte[]{4})))
                .hasFieldOrPropertyWithValue("identifier", ExceptionIdentifier.STALE_EPOCH);
    }

    private List<Integer> suitesOf(Person person, ConversationDto conversation) {
        return delivery.directory(person.user(), conversation.id()).stream()
                .filter(entry -> entry.userId().equals(person.user().getId()))
                .flatMap(entry -> entry.devices().stream())
                .findFirst().orElseThrow().suites();
    }

    @Test
    @DisplayName("a group whose every holding device is gone restarts at epoch 0 under a new group id, and not before")
    void orphanedGroupsRestart() {
        Person ania = person("Ania");
        Person bartek = person("Bartek");
        ConversationDto conversation = group(ania, bartek);
        delivery.commit(ania.user(), conversation.id(), new CommitRequest(ania.device().getId(), 0L, random(8),
                random(8), List.of(bartek.device().getId())));

        revoke(ania.device());
        assertThat(conversations.get(bartek.user(), conversation.id()).epoch()).isEqualTo(1L);

        revoke(bartek.device());
        ConversationDto restarted = conversations.get(bartek.user(), conversation.id());
        assertThat(restarted.epoch()).isZero();
        assertThat(restarted.groupId()).isNotEqualTo(conversation.groupId());
        assertThat(jdbc.queryForObject("select count(*) from conversation_devices where conversation_id = ?",
                Integer.class, conversation.id())).isZero();
    }

    @Test
    @DisplayName("a group whose last holder could not join from its welcome restarts")
    void rejectedWelcomeRestarts() {
        Person ania = person("Ania");
        Person bartek = person("Bartek");
        ConversationDto conversation = group(ania, bartek);
        delivery.commit(ania.user(), conversation.id(), new CommitRequest(ania.device().getId(), 0L, random(8),
                random(8), List.of(bartek.device().getId())));
        revoke(ania.device());
        Long welcome = welcomesOf(bartek).getFirst().id();

        delivery.dropWelcome(bartek.user(), bartek.device().getId(), welcome, true);

        assertThat(welcomesOf(bartek)).isEmpty();
        assertThat(conversations.get(bartek.user(), conversation.id()).epoch()).isZero();
    }

    private void revoke(CryptoDevice device) {
        transactions.executeWithoutResult(status -> {
            CryptoDevice live = devices.findById(device.getId()).orElseThrow();
            live.revokeAt(Instant.now());
            devices.save(live);
            keyDirectory.devicesRevoked(List.of(live), Instant.now());
        });
    }
}

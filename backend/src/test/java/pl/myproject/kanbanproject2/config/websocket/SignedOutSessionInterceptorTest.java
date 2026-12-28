package pl.myproject.kanbanproject2.config.websocket;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.userdetails.UserDetailsService;
import pl.myproject.kanbanproject2.config.security.JwtService;
import pl.myproject.kanbanproject2.user.UserRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SignedOutSessionInterceptorTest {

    private static final MessageChannel CHANNEL = mock(MessageChannel.class);
    private static final Instant CONNECTED_AT = Instant.parse("2026-10-20T10:00:00Z");

    private final AtomicReference<Instant> now = new AtomicReference<>(CONNECTED_AT.plusSeconds(60));
    private UserRepository users;
    private StompSessionUsers sessionUsers;
    private SignedOutSessionInterceptor outbound;
    private WebSocketAuthInterceptor inbound;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        Clock clock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneId.of("UTC");
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        sessionUsers = new StompSessionUsers(users, clock);
        outbound = new SignedOutSessionInterceptor(sessionUsers);
        inbound = new WebSocketAuthInterceptor(mock(JwtService.class), mock(UserDetailsService.class), sessionUsers);
        sessionUsers.register("s1", 4, CONNECTED_AT);
    }

    @Test
    @DisplayName("a session whose account is still signed in gets its frames")
    void passesFramesWhileSignedIn() {
        when(users.findSessionRevocations(any())).thenReturn(List.of());
        var frame = frame("/user/queue/messages");

        assertThat(outbound.preSend(frame, CHANNEL)).isSameAs(frame);
    }

    @Test
    @DisplayName("signing out everywhere turns the next frame into an ERROR, which closes the socket")
    void closesASignedOutSession() {
        when(users.findSessionRevocations(any())).thenReturn(List.of(revoked(4, CONNECTED_AT.plusSeconds(30))));

        Message<?> sent = outbound.preSend(frame("/topic/boards.7.chat"), CHANNEL);

        assertThat(sent).isNotNull();
        var accessor = StompHeaderAccessor.wrap(sent);
        assertThat(accessor.getCommand())
                .as("a dropped frame would leave the socket open, receiving the next one")
                .isEqualTo(StompCommand.ERROR);
        assertThat(accessor.getSessionId()).isEqualTo("s1");
    }

    @Test
    @DisplayName("a revocation older than the connection leaves it open")
    void anOlderRevocationLeavesTheSessionAlone() {
        when(users.findSessionRevocations(any())).thenReturn(List.of(revoked(4, CONNECTED_AT.minusSeconds(30))));
        var frame = frame("/topic/boards.7");

        assertThat(outbound.preSend(frame, CHANNEL)).isSameAs(frame);
    }

    @Test
    @DisplayName("the account is asked again only every few seconds, and once signed out stays signed out")
    void cachesTheAnswer() {
        when(users.findSessionRevocations(any()))
                .thenReturn(List.of(), List.of(revoked(4, CONNECTED_AT.plusSeconds(1))));

        for (int i = 0; i < 10; i++) {
            outbound.preSend(frame("/topic/boards.7"), CHANNEL);
        }
        verify(users, times(1)).findSessionRevocations(any());

        now.set(now.get().plus(StompSessionUsers.RECHECK_AFTER).plus(Duration.ofMillis(1)));
        assertThat(sessionUsers.isSignedOut("s1")).isTrue();
        now.set(now.get().plusSeconds(60));
        assertThat(sessionUsers.isSignedOut("s1")).isTrue();
        verify(users, times(2)).findSessionRevocations(any());
    }

    @Test
    @DisplayName("one look-up covers everyone connected, and closes only the sessions opened before their own sign-out")
    void oneLookupCoversEveryone() {
        for (int user = 100; user < 150; user++) {
            sessionUsers.register("session-" + user, user, CONNECTED_AT);
        }
        sessionUsers.register("signed-in-again", 100, CONNECTED_AT.plusSeconds(40));
        when(users.findSessionRevocations(any())).thenReturn(List.of(revoked(100, CONNECTED_AT.plusSeconds(30))));

        assertThat(sessionUsers.isSignedOut("session-100")).isTrue();
        assertThat(sessionUsers.isSignedOut("signed-in-again")).isFalse();
        for (int user = 101; user < 150; user++) {
            assertThat(sessionUsers.isSignedOut("session-" + user)).isFalse();
        }

        Set<Integer> everyone = IntStream.range(100, 150).boxed().collect(Collectors.toSet());
        everyone.add(4);
        verify(users, times(1)).findSessionRevocations(any());
        verify(users).findSessionRevocations(everyone);
    }

    @Test
    @DisplayName("frames leaving on several threads at once wait for one look-up instead of each making their own")
    void threadsShareALookup() throws Exception {
        when(users.findSessionRevocations(any())).thenAnswer(call -> {
            Thread.sleep(100);
            return List.of(revoked(4, CONNECTED_AT.plusSeconds(30)));
        });
        for (int i = 0; i < 8; i++) {
            sessionUsers.register("tab-" + i, 4, CONNECTED_AT);
        }
        var start = new CyclicBarrier(8);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var answers = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 8; i++) {
                String tab = "tab-" + i;
                answers.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return sessionUsers.isSignedOut(tab);
                }));
            }
            for (var answer : answers) {
                assertThat(answer.get(10, TimeUnit.SECONDS))
                        .as("a thread answered before the look-up it was waiting for had finished")
                        .isTrue();
            }
        }
        verify(users, times(1)).findSessionRevocations(any());
    }

    @Test
    @DisplayName("a session that connects just after a look-up is covered by the next one, within the same few seconds")
    void aLateSessionIsCheckedInTime() {
        when(users.findSessionRevocations(any())).thenReturn(List.of());
        sessionUsers.isSignedOut("s1");

        now.set(now.get().plusSeconds(1));
        Instant connected = now.get();
        sessionUsers.register("late", 5, connected);
        when(users.findSessionRevocations(any())).thenReturn(List.of(revoked(5, connected.plusSeconds(1))));

        now.set(connected.plus(StompSessionUsers.RECHECK_AFTER));
        assertThat(sessionUsers.isSignedOut("late")).isTrue();
        verify(users).findSessionRevocations(Set.of(4, 5));
    }

    @Test
    @DisplayName("a look-up that failed answers for nobody: the next frame asks again")
    void aFailedLookupIsRepeated() {
        when(users.findSessionRevocations(any()))
                .thenThrow(new IllegalStateException("no connection"))
                .thenReturn(List.of(revoked(4, CONNECTED_AT.plusSeconds(30))));

        assertThatThrownBy(() -> sessionUsers.isSignedOut("s1")).isInstanceOf(IllegalStateException.class);
        assertThat(sessionUsers.isSignedOut("s1")).isTrue();
    }

    @Test
    @DisplayName("a signed-out session cannot send, by SEND or MESSAGE, or subscribe, and the refusal closes it")
    void refusesFramesFromASignedOutSession() {
        when(users.findSessionRevocations(any())).thenReturn(List.of(revoked(4, CONNECTED_AT.plusSeconds(30))));

        for (StompCommand command : new StompCommand[] {StompCommand.SEND, StompCommand.MESSAGE, StompCommand.SUBSCRIBE}) {
            assertThatThrownBy(() -> inbound.preSend(inboundFrame(command), CHANNEL))
                    .as("%s from a revoked session reached the broker", command)
                    .isInstanceOf(AccessDeniedException.class);
        }
        assertThatCode(() -> inbound.preSend(inboundFrame(StompCommand.DISCONNECT), CHANNEL))
                .doesNotThrowAnyException();
    }

    private static UserRepository.SessionRevocation revoked(Integer userId, Instant at) {
        return new UserRepository.SessionRevocation() {
            @Override
            public Integer getUserId() {
                return userId;
            }

            @Override
            public Instant getRevokedAt() {
                return at;
            }
        };
    }

    private static Message<byte[]> frame(String destination) {
        var accessor = SimpMessageHeaderAccessor.create(SimpMessageType.MESSAGE);
        accessor.setSessionId("s1");
        accessor.setDestination(destination);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    private static Message<byte[]> inboundFrame(StompCommand command) {
        var accessor = StompHeaderAccessor.create(command);
        accessor.setSessionId("s1");
        accessor.setDestination("/app/chat.sendMessage");
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}

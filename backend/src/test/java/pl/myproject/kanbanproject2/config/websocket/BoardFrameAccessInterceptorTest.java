package pl.myproject.kanbanproject2.config.websocket;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import pl.myproject.kanbanproject2.board.BoardService;
import pl.myproject.kanbanproject2.user.UserRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BoardFrameAccessInterceptorTest {

    private static final MessageChannel CHANNEL = mock(MessageChannel.class);
    private static final Instant START = Instant.parse("2026-10-20T10:00:00Z");

    private final AtomicReference<Instant> now = new AtomicReference<>(START);
    private BoardService boardService;
    private StompSessionUsers sessionUsers;
    private BoardViewers boardViewers;
    private BoardFrameAccessInterceptor interceptor;

    @BeforeEach
    void setUp() {
        boardService = mock(BoardService.class);
        Clock clock = new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        sessionUsers = new StompSessionUsers(mock(UserRepository.class), clock);
        boardViewers = new BoardViewers(boardService, clock);
        interceptor = new BoardFrameAccessInterceptor(sessionUsers, boardViewers);
        sessionUsers.register("s1", 4, START);
    }

    @Test
    @DisplayName("a member still on the board gets its frames")
    void passesFramesToAMember() {
        when(boardService.viewerIds(7)).thenReturn(List.of(3, 4));
        var frame = frame("s1", "/topic/boards.7.chat");

        assertThat(interceptor.preSend(frame, CHANNEL)).isSameAs(frame);
    }

    @Test
    @DisplayName("a subscription made while a member stops receiving once the member is removed")
    void withholdsFramesOnceAccessIsLost() {
        when(boardService.viewerIds(7)).thenReturn(List.of(3, 4), List.of(3));

        assertThat(interceptor.preSend(frame("s1", "/topic/boards.7.chat"), CHANNEL)).isNotNull();
        now.set(START.plus(StompSessionUsers.RECHECK_AFTER).plusMillis(1));

        assertThat(interceptor.preSend(frame("s1", "/topic/boards.7.chat"), CHANNEL))
                .as("the broker still holds the subscription, so only this check keeps the chat from a "
                        + "removed member")
                .isNull();
        assertThat(interceptor.preSend(frame("s1", "/topic/boards.7"), CHANNEL)).isNull();
    }

    @Test
    @DisplayName("the answer is reused for a few seconds rather than asked of the database per frame")
    void cachesTheAnswerBriefly() {
        when(boardService.viewerIds(7)).thenReturn(List.of(4));

        for (int i = 0; i < 20; i++) {
            interceptor.preSend(frame("s1", "/topic/boards.7"), CHANNEL);
        }
        now.set(START.plus(Duration.ofSeconds(4)));
        interceptor.preSend(frame("s1", "/topic/boards.7.chat"), CHANNEL);
        verify(boardService, times(1)).viewerIds(7);

        now.set(START.plus(StompSessionUsers.RECHECK_AFTER).plusMillis(1));
        interceptor.preSend(frame("s1", "/topic/boards.7"), CHANNEL);
        verify(boardService, times(2)).viewerIds(7);
    }

    @Test
    @DisplayName("everyone connected to a board shares one look-up, and somebody who is not on it still gets nothing")
    void oneLookupServesTheWholeBoard() {
        when(boardService.viewerIds(7)).thenReturn(IntStream.range(100, 150).boxed().toList());
        for (int user = 100; user < 151; user++) {
            sessionUsers.register("session-" + user, user, START);
        }

        for (int user = 100; user < 150; user++) {
            assertThat(interceptor.preSend(frame("session-" + user, "/topic/boards.7"), CHANNEL)).isNotNull();
        }
        assertThat(interceptor.preSend(frame("session-150", "/topic/boards.7"), CHANNEL)).isNull();

        verify(boardService, times(1)).viewerIds(7);
    }

    @Test
    @DisplayName("frames leaving on several threads at once wait for one look-up instead of each making their own")
    void threadsShareALookup() throws Exception {
        when(boardService.viewerIds(7)).thenAnswer(call -> {
            Thread.sleep(100);
            return List.of(4);
        });
        var start = new CyclicBarrier(8);
        try (var pool = Executors.newFixedThreadPool(8)) {
            var sent = new ArrayList<Future<Message<?>>>();
            for (int i = 0; i < 8; i++) {
                sent.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return interceptor.preSend(frame("s1", "/topic/boards.7"), CHANNEL);
                }));
            }
            for (var one : sent) {
                assertThat(one.get(10, TimeUnit.SECONDS)).isNotNull();
            }
        }
        verify(boardService, times(1)).viewerIds(7);
    }

    @Test
    @DisplayName("somebody who joins gets frames as soon as they subscribe, without waiting for the list to be read again")
    void aNewMemberIsNotKeptWaiting() {
        when(boardService.viewerIds(7)).thenReturn(List.of(3));
        assertThat(interceptor.preSend(frame("s1", "/topic/boards.7"), CHANNEL)).isNull();

        boardViewers.admit(7, 4);

        assertThat(interceptor.preSend(frame("s1", "/topic/boards.7"), CHANNEL)).isNotNull();
        verify(boardService, times(1)).viewerIds(7);
    }

    @Test
    @DisplayName("being let in does not outlast the list: the next reading decides again")
    void admissionEndsWithTheList() {
        when(boardService.viewerIds(7)).thenReturn(List.of(3));
        interceptor.preSend(frame("s1", "/topic/boards.7"), CHANNEL);
        now.set(START.plusSeconds(4));
        boardViewers.admit(7, 4);

        now.set(START.plus(StompSessionUsers.RECHECK_AFTER).plusMillis(1));

        assertThat(interceptor.preSend(frame("s1", "/topic/boards.7"), CHANNEL)).isNull();
    }

    @Test
    @DisplayName("a board nobody has heard from in a while is forgotten")
    void quietBoardsAreForgotten() {
        when(boardService.viewerIds(any())).thenReturn(List.of(4));
        interceptor.preSend(frame("s1", "/topic/boards.7"), CHANNEL);
        now.set(START.plus(StompSessionUsers.RECHECK_AFTER).plusMillis(1));

        interceptor.preSend(frame("s1", "/topic/boards.8"), CHANNEL);

        assertThat(boardViewers.size()).isEqualTo(1);
    }

    @Test
    @DisplayName("a frame for a session that has just closed is left alone")
    void leavesAnUnknownSessionAlone() {
        var frame = frame("gone", "/topic/boards.7");

        assertThat(interceptor.preSend(frame, CHANNEL)).isSameAs(frame);
        verifyNoInteractions(boardService);
    }

    @Test
    @DisplayName("direct messages, errors and frames that are not MESSAGEs are not this check's business")
    void leavesOtherFramesAlone() {
        var direct = frame("s1", "/user/queue/messages");
        var connected = MessageBuilder.createMessage(new byte[0], headers(SimpMessageType.CONNECT_ACK, "s1", null));

        assertThat(interceptor.preSend(direct, CHANNEL)).isSameAs(direct);
        assertThat(interceptor.preSend(connected, CHANNEL)).isSameAs(connected);
        verifyNoInteractions(boardService);
    }

    @Test
    @DisplayName("a disconnected session is forgotten")
    void forgetsADisconnectedSession() {
        sessionUsers.onDisconnect(new SessionDisconnectEvent(this,
                MessageBuilder.createMessage(new byte[0], headers(SimpMessageType.DISCONNECT, "s1", null)),
                "s1", CloseStatus.NORMAL));

        assertThat(sessionUsers.userOf("s1")).isNull();
        assertThat(sessionUsers.size()).isZero();
    }

    private static Message<byte[]> frame(String sessionId, String destination) {
        return MessageBuilder.createMessage(new byte[0], headers(SimpMessageType.MESSAGE, sessionId, destination));
    }

    private static org.springframework.messaging.MessageHeaders headers(SimpMessageType type, String sessionId,
                                                                         String destination) {
        var accessor = SimpMessageHeaderAccessor.create(type);
        accessor.setSessionId(sessionId);
        accessor.setDestination(destination);
        return accessor.getMessageHeaders();
    }
}

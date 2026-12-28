package pl.myproject.kanbanproject2.config.websocket;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import pl.myproject.kanbanproject2.config.security.JwtService;
import pl.myproject.kanbanproject2.user.UserRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

@Component
public class StompSessionUsers {

    static final Duration RECHECK_AFTER = Duration.ofSeconds(5);

    private record Session(Integer userId, Instant tokenIssuedAt, AtomicBoolean signedOut) {
    }

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();
    private final UserRepository users;
    private final Clock clock;
    private volatile Instant checkedAt = Instant.EPOCH;

    @Autowired
    public StompSessionUsers(UserRepository users) {
        this(users, Clock.systemUTC());
    }

    StompSessionUsers(UserRepository users, Clock clock) {
        this.users = users;
        this.clock = clock;
    }

    public void register(String sessionId, Integer userId, Instant tokenIssuedAt) {
        if (sessionId != null && userId != null && tokenIssuedAt != null) {
            sessions.put(sessionId, new Session(userId, tokenIssuedAt, new AtomicBoolean()));
        }
    }

    public Integer userOf(String sessionId) {
        Session session = sessionId == null ? null : sessions.get(sessionId);
        return session == null ? null : session.userId();
    }

    public boolean isSignedOut(String sessionId) {
        Session session = sessionId == null ? null : sessions.get(sessionId);
        if (session == null) {
            return false;
        }
        Instant now = clock.instant();
        if (!session.signedOut().get() && !checkedRecently(now)) {
            checkEverySession(now);
        }
        return session.signedOut().get();
    }

    private boolean checkedRecently(Instant now) {
        return checkedAt.plus(RECHECK_AFTER).isAfter(now);
    }

    private synchronized void checkEverySession(Instant now) {
        if (checkedRecently(now)) {
            return;
        }
        var connected = sessions.values().stream().map(Session::userId).collect(Collectors.toSet());
        var revokedAt = new HashMap<Integer, Instant>();
        users.findSessionRevocations(connected).forEach(row -> revokedAt.put(row.getUserId(), row.getRevokedAt()));
        for (Session session : sessions.values()) {
            if (JwtService.isRevoked(session.tokenIssuedAt(), revokedAt.get(session.userId()))) {
                session.signedOut().set(true);
            }
        }
        checkedAt = now;
    }

    @EventListener
    public void onDisconnect(SessionDisconnectEvent event) {
        if (event.getSessionId() != null) {
            sessions.remove(event.getSessionId());
        }
    }

    int size() {
        return sessions.size();
    }
}

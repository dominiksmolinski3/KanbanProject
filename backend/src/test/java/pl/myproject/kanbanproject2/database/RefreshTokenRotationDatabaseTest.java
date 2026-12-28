package pl.myproject.kanbanproject2.database;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;
import pl.myproject.kanbanproject2.config.security.RefreshTokenService;
import pl.myproject.kanbanproject2.config.websocket.StompSessionUsers;
import pl.myproject.kanbanproject2.exception.GlobalException;
import pl.myproject.kanbanproject2.user.User;
import pl.myproject.kanbanproject2.user.UserRepository;
import pl.myproject.kanbanproject2.user.auth.ActiveDeviceMapper;
import pl.myproject.kanbanproject2.user.auth.DeviceContext;
import pl.myproject.kanbanproject2.user.auth.RefreshTokenRepository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringJUnitConfig({DatabaseTestConfiguration.class, RefreshTokenRotationDatabaseTest.Beans.class})
class RefreshTokenRotationDatabaseTest {

    @Configuration
    static class Beans {
        @Bean
        ActiveDeviceMapper activeDeviceMapper() {
            return new ActiveDeviceMapper();
        }

        @Bean
        RefreshTokenService refreshTokenService(RefreshTokenRepository tokens, ActiveDeviceMapper mapper) {
            return new RefreshTokenService(tokens, mapper, 2_592_000_000L, 7_776_000_000L, event -> { });
        }
    }

    @Autowired
    private RefreshTokenService service;

    @Autowired
    private UserRepository users;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private User account() {
        return transactions.execute(status -> {
            var user = new User("someone", "rotation-" + UUID.randomUUID() + "@example.test", "hashed");
            user.setEnabled(true);
            return users.save(user);
        });
    }

    private int liveSessions(User user) {
        return jdbc.queryForObject(
                "select count(*) from refresh_tokens where user_id = ? and revoked_at is null", Integer.class, user.getId());
    }

    @Test
    @DisplayName("signing out everywhere ends that account's open sockets only, and one query checks everyone connected")
    void openSocketsAreCheckedTogether() {
        var sockets = new StompSessionUsers(users);
        Instant connected = Instant.now().minusSeconds(60);
        var leaver = account();
        var others = List.of(account(), account(), account());
        sockets.register("leaver", leaver.getId(), connected);
        others.forEach(other -> sockets.register("other-" + other.getId(), other.getId(), connected));
        transactions.executeWithoutResult(status ->
                service.revokeAllFor(users.findById(leaver.getId()).orElseThrow()));

        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        assertThat(sockets.isSignedOut("leaver")).isTrue();
        assertThat(others).noneMatch(other -> sockets.isSignedOut("other-" + other.getId()));
        assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("replaying a spent token withdraws every session, and the withdrawal survives the refusal")
    void reuseWithdrawsEverythingForGood() {
        var user = account();
        var first = service.issue(user, new DeviceContext("203.0.113.1", "device-a"));
        service.issue(user, new DeviceContext("203.0.113.2", "device-b"));
        service.rotate(first.token(), DeviceContext.unknown());
        assertThat(liveSessions(user)).isEqualTo(2);

        assertThatThrownBy(() -> service.rotate(first.token(), DeviceContext.unknown()))
                .isInstanceOf(GlobalException.class);

        assertThat(liveSessions(user))
                .as("the refusal rolled the withdrawal back, so a thief's chain lives on")
                .isZero();
        assertThat(jdbc.queryForObject("select sessions_revoked_at is not null from users where id = ?",
                Boolean.class, user.getId()))
                .as("access tokens issued before the reuse would keep working until they expire")
                .isTrue();
    }

    @Test
    @DisplayName("a token replaced by signing in again on the same device is refused without signing anyone out")
    void aReplacedTokenIsOnlyRefused() {
        var user = account();
        var laptop = new DeviceContext("203.0.113.1", "same-browser");
        var replaced = service.issue(user, laptop);
        service.issue(user, laptop);
        service.issue(user, new DeviceContext("203.0.113.2", "phone"));

        assertThatThrownBy(() -> service.rotate(replaced.token(), laptop))
                .isInstanceOf(GlobalException.class);

        assertThat(liveSessions(user)).as("the new sign-in and the phone stay signed in").isEqualTo(2);
        assertThat(jdbc.queryForObject("select sessions_revoked_at is null from users where id = ?",
                Boolean.class, user.getId())).isTrue();
    }

    @Test
    @DisplayName("a session ended from the device list is refused there without signing out the device that ended it")
    void anEndedSessionIsOnlyRefused() {
        var user = account();
        var ended = service.issue(user, new DeviceContext("203.0.113.1", "old-tablet"));
        service.issue(user, new DeviceContext("203.0.113.2", "phone"));
        service.revokeSession(user, ended.sessionId());

        assertThatThrownBy(() -> service.rotate(ended.token(), DeviceContext.unknown()))
                .isInstanceOf(GlobalException.class);

        assertThat(liveSessions(user)).isEqualTo(1);
    }

    @Test
    @DisplayName("a signed-out token presented again is refused and changes nothing")
    void aSignedOutTokenIsOnlyRefused() {
        var user = account();
        var signedOut = service.issue(user, new DeviceContext("203.0.113.1", "browser"));
        service.issue(user, new DeviceContext("203.0.113.2", "phone"));
        service.revoke(signedOut.token());

        assertThatThrownBy(() -> service.rotate(signedOut.token(), DeviceContext.unknown()))
                .isInstanceOf(GlobalException.class);

        assertThat(liveSessions(user)).isEqualTo(1);
    }

    @Test
    @DisplayName("two rotations of one token at the same moment cannot both succeed and fork the session")
    void simultaneousRotationsAreSerialised() throws Exception {
        var user = account();
        var token = service.issue(user, DeviceContext.unknown()).token();
        var start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<Boolean>> attempts = new ArrayList<>();
        try {
            for (int i = 0; i < 2; i++) {
                attempts.add(pool.submit(() -> {
                    start.await();
                    try {
                        service.rotate(token, DeviceContext.unknown());
                        return true;
                    } catch (GlobalException refused) {
                        return false;
                    }
                }));
            }
            start.countDown();
            List<Boolean> outcomes = new ArrayList<>();
            for (Future<Boolean> attempt : attempts) {
                outcomes.add(attempt.get(30, TimeUnit.SECONDS));
            }

            assertThat(Collections.frequency(outcomes, true))
                    .as("both rotations went through, so one token became two live chains")
                    .isEqualTo(1);
            assertThat(liveSessions(user))
                    .as("the second presentation is reuse, which withdraws the chain the first one started")
                    .isZero();
        } finally {
            pool.shutdownNow();
        }
    }
}

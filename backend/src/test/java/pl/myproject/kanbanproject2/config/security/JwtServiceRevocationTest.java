package pl.myproject.kanbanproject2.config.security;

import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.security.WeakKeyException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import pl.myproject.kanbanproject2.user.User;

import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtServiceRevocationTest {

    private JwtService jwtService;
    private User user;
    private String token;
    private Instant issuedAt;

    @BeforeEach
    void setUp() {
        jwtService = new JwtService();
        ReflectionTestUtils.setField(jwtService, "secretKey", Base64.getEncoder().encodeToString(new byte[64]));
        ReflectionTestUtils.setField(jwtService, "jwtExpiration", 900_000L);
        user = new User("someone", "someone@example.test", "hashed");
        token = jwtService.generateToken(user);
        issuedAt = jwtService.issuedAt(token);
    }

    @Test
    @DisplayName("JWT signing requires at least 32 decoded key bytes")
    void minimumSigningKeyLength() {
        var minimum = new JwtService();
        ReflectionTestUtils.setField(minimum, "jwtExpiration", 900_000L);
        ReflectionTestUtils.setField(minimum, "secretKey", Base64.getEncoder().encodeToString(new byte[31]));
        assertThatThrownBy(() -> minimum.generateToken(user)).isInstanceOf(WeakKeyException.class);

        ReflectionTestUtils.setField(minimum, "secretKey", Base64.getEncoder().encodeToString(new byte[32]));
        assertThat(minimum.isTokenValid(minimum.generateToken(user), user)).isTrue();
    }

    @Test
    @DisplayName("a token is valid only for the account it names")
    void aTokenBelongsToOneAccount() {
        var someoneElse = new User("other", "other@example.test", "hashed");

        assertThat(jwtService.isTokenValid(token, someoneElse)).isFalse();
    }

    @Test
    @DisplayName("a token signed with another key is refused, on the first read and on every later one")
    void aForeignSignatureIsRefused() {
        var foreign = new JwtService();
        byte[] otherKey = new byte[64];
        otherKey[0] = 1;
        ReflectionTestUtils.setField(foreign, "secretKey", Base64.getEncoder().encodeToString(otherKey));
        ReflectionTestUtils.setField(foreign, "jwtExpiration", 900_000L);
        String forged = foreign.generateToken(user);

        assertThat(jwtService.isTokenValid(token, user)).isTrue();
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> jwtService.isTokenValid(forged, user)).isInstanceOf(JwtException.class);
            assertThatThrownBy(() -> jwtService.extractUsername(forged)).isInstanceOf(JwtException.class);
        }
    }

    @Test
    @DisplayName("an account that never signed out everywhere keeps its tokens")
    void noRevocationKeepsTheToken() {
        assertThat(jwtService.isTokenValid(token, user)).isTrue();
    }

    @Test
    @DisplayName("signing out everywhere ends a token issued before it, though it has not expired")
    void revocationEndsAnOlderToken() {
        user.setSessionsRevokedAt(issuedAt.plusSeconds(1));

        assertThat(jwtService.isTokenValid(token, user))
                .as("the access token outlived the password change or the theft by up to fifteen minutes")
                .isFalse();
    }

    @Test
    @DisplayName("a token issued in the same second as the revocation survives, since iat has whole seconds")
    void theSessionIssuedRightAfterTheRevocationIsKept() {
        user.setSessionsRevokedAt(issuedAt.plus(Duration.ofMillis(900)));

        assertThat(jwtService.isTokenValid(token, user))
                .as("an email change issues a new session in the same request as its revocation")
                .isTrue();
    }

    @Test
    @DisplayName("a revocation older than the token leaves it alone")
    void anOlderRevocationLeavesANewerToken() {
        user.setSessionsRevokedAt(issuedAt.minusSeconds(30));

        assertThat(jwtService.isTokenValid(token, user)).isTrue();
    }
}

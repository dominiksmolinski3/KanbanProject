package pl.myproject.kanbanproject2.messaging;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface MlsWelcomeRepository extends JpaRepository<MlsWelcome, Long> {

    @Modifying(flushAutomatically = true)
    @Query(value = """
            WITH shared AS (
                INSERT INTO mls_welcome_bodies (conversation_id, seq, body) VALUES (:conversationId, :seq, :body)
            )
            INSERT INTO mls_welcomes (device_id, conversation_id, seq, created_at)
            SELECT id, :conversationId, :seq, :now FROM crypto_devices WHERE id IN (:deviceIds)
            """, nativeQuery = true)
    int welcomeAll(@Param("deviceIds") Collection<Long> deviceIds, @Param("conversationId") Long conversationId,
                   @Param("seq") long seq, @Param("body") byte[] body, @Param("now") Instant now);

    @Query("SELECT welcome.id AS id, shared.conversationId AS conversationId, shared.seq AS seq, shared.body AS body "
            + "FROM MlsWelcome welcome JOIN MlsWelcomeBody shared "
            + "ON shared.conversationId = welcome.conversation.id AND shared.seq = welcome.seq "
            + "WHERE welcome.device = :device AND welcome.conversation.suite IN :suites ORDER BY welcome.id")
    List<WaitingWelcome> findFor(@Param("device") CryptoDevice device, @Param("suites") Collection<Integer> suites);

    @Query("SELECT welcome.conversation.id FROM MlsWelcome welcome WHERE welcome.id = :id AND welcome.device = :device")
    Optional<Long> findConversationId(@Param("id") Long id, @Param("device") CryptoDevice device);

    @Query("SELECT COUNT(welcome) > 0 FROM MlsWelcome welcome "
            + "WHERE welcome.device = :device AND welcome.conversation.id = :conversationId")
    boolean isWaiting(@Param("device") CryptoDevice device, @Param("conversationId") Long conversationId);

    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM MlsWelcome welcome WHERE welcome.id = :id AND welcome.device = :device")
    int deleteForDevice(@Param("id") Long id, @Param("device") CryptoDevice device);

    @Modifying(flushAutomatically = true)
    @Query("DELETE FROM MlsWelcome welcome WHERE welcome.device IN :devices")
    int deleteAllFor(@Param("devices") Collection<CryptoDevice> devices);

    @Modifying
    @Query("DELETE FROM MlsWelcomeBody shared WHERE NOT EXISTS (SELECT 1 FROM MlsWelcome welcome "
            + "WHERE welcome.conversation.id = shared.conversationId AND welcome.seq = shared.seq)")
    int deleteBodiesNobodyWaitsFor();

    interface WaitingWelcome {
        Long getId();

        Long getConversationId();

        long getSeq();

        byte[] getBody();
    }
}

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
            INSERT INTO mls_welcomes (device_id, conversation_id, seq, body, created_at)
            SELECT id, :conversationId, :seq, :body, :now FROM crypto_devices WHERE id IN (:deviceIds)
            """, nativeQuery = true)
    int welcomeAll(@Param("deviceIds") Collection<Long> deviceIds, @Param("conversationId") Long conversationId,
                   @Param("seq") long seq, @Param("body") byte[] body, @Param("now") Instant now);

    @Query("SELECT welcome FROM MlsWelcome welcome JOIN FETCH welcome.conversation "
            + "WHERE welcome.device = :device ORDER BY welcome.id")
    List<MlsWelcome> findFor(@Param("device") CryptoDevice device);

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
}

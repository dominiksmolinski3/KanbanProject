package pl.myproject.kanbanproject2.messaging;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public interface LogSigningKeyRepository extends JpaRepository<LogSigningKey, String> {

    List<LogSigningKey> findAllByOrderByAddedAtAsc();

    @Modifying
    @Query(value = """
            INSERT INTO log_signing_keys (key_id, public_key, public_key_ml_dsa, added_at)
            VALUES (:keyId, :publicKey, :publicKeyMlDsa, :addedAt)
            ON CONFLICT (key_id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("keyId") String keyId, @Param("publicKey") byte[] publicKey,
                       @Param("publicKeyMlDsa") byte[] publicKeyMlDsa, @Param("addedAt") Instant addedAt);
}

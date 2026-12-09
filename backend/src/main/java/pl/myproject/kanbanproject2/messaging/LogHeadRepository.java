package pl.myproject.kanbanproject2.messaging;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;

@Repository
public interface LogHeadRepository extends JpaRepository<LogHead, Long> {

    Optional<LogHead> findFirstByOrderByTreeSizeDesc();

    @Modifying
    @Query(value = """
            INSERT INTO log_heads (tree_size, root_hash, signed_at, key_id, signature, signature_ml_dsa)
            VALUES (:treeSize, :rootHash, :signedAt, :keyId, :signature, :signatureMlDsa)
            ON CONFLICT (tree_size) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("treeSize") long treeSize, @Param("rootHash") byte[] rootHash,
                       @Param("signedAt") Instant signedAt, @Param("keyId") String keyId,
                       @Param("signature") byte[] signature, @Param("signatureMlDsa") byte[] signatureMlDsa);
}

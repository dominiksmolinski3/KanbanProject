package pl.myproject.kanbanproject2.messaging;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface LogLeafRepository extends JpaRepository<LogLeaf, Long> {

    @Query("SELECT leaf.leafHash FROM LogLeaf leaf WHERE leaf.leafIndex >= :from AND leaf.leafIndex < :to ORDER BY leaf.leafIndex")
    List<byte[]> hashesBetween(@Param("from") long from, @Param("to") long to);

    @Query(value = "SELECT tree_size FROM log_state WHERE id = 1 FOR UPDATE", nativeQuery = true)
    long lockSize();

    @Query(value = "SELECT tree_size FROM log_state WHERE id = 1", nativeQuery = true)
    long size();

    @Modifying
    @Query(value = "UPDATE log_state SET tree_size = :size WHERE id = 1", nativeQuery = true)
    void setSize(@Param("size") long size);
}

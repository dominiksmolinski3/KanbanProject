package pl.myproject.kanbanproject2.board;

import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import pl.myproject.kanbanproject2.user.User;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Repository
public interface BoardRepository extends JpaRepository<Board, Integer> {

    @Query("""
            SELECT DISTINCT board FROM Board board
            LEFT JOIN board.members member
            WHERE board.owner = :user OR member = :user
            ORDER BY board.id
            """)
    @EntityGraph(attributePaths = {"owner", "members"})
    List<Board> findVisibleTo(@Param("user") User user);

    @EntityGraph(attributePaths = {"owner", "members"})
    List<Board> findByOwnerOrderByIdAsc(User owner);

    @EntityGraph(attributePaths = {"owner", "members"})
    Optional<Board> findFirstByOwnerIsNullOrderByIdAsc();

    @EntityGraph(attributePaths = {"owner", "members"})
    Optional<Board> findWithMembersById(Integer id);

    @Query("""
            SELECT board FROM Board board JOIN FETCH board.owner
            ORDER BY (SELECT COUNT(task) FROM Task task WHERE task.board = board) DESC, board.id
            LIMIT 1
            """)
    Optional<Board> findFullest();

    @Query(value = """
            SELECT user_id FROM board_members WHERE board_id = :boardId
            UNION
            SELECT owner_id FROM boards WHERE id = :boardId AND owner_id IS NOT NULL
            """, nativeQuery = true)
    List<Integer> findViewerIds(@Param("boardId") Integer boardId);

    @Query(value = """
            WITH mine AS (
                SELECT id FROM boards WHERE owner_id = :userId
                UNION SELECT board_id FROM board_members WHERE user_id = :userId)
            SELECT owner_id FROM boards WHERE id IN (SELECT id FROM mine) AND owner_id IN (:others)
            UNION SELECT user_id FROM board_members WHERE board_id IN (SELECT id FROM mine) AND user_id IN (:others)
            """, nativeQuery = true)
    Set<Integer> findPeersAmong(@Param("userId") Integer userId, @Param("others") Collection<Integer> others);

    @Query(value = "SELECT role FROM board_members WHERE board_id = :boardId AND user_id = :userId",
            nativeQuery = true)
    @QueryHints(@QueryHint(name = "org.hibernate.query.native.spaces", value = "board_members"))
    Optional<String> findMemberRole(@Param("boardId") Integer boardId, @Param("userId") Integer userId);

    @Query(value = "SELECT user_id, role FROM board_members WHERE board_id = :boardId", nativeQuery = true)
    List<Object[]> findMemberRoles(@Param("boardId") Integer boardId);

    @Query(value = "SELECT board_id, user_id, role FROM board_members WHERE board_id IN (:boardIds)",
            nativeQuery = true)
    List<Object[]> findMemberRolesIn(@Param("boardIds") Collection<Integer> boardIds);

    @Modifying
    @Query(value = "UPDATE board_members SET role = :role WHERE board_id = :boardId AND user_id = :userId",
            nativeQuery = true)
    // Callers saveAndFlush the membership first, or this runs before the row exists and updates nothing.
    int updateMemberRole(@Param("boardId") Integer boardId, @Param("userId") Integer userId,
                          @Param("role") String role);
}

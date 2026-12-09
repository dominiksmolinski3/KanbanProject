package pl.myproject.kanbanproject2.messaging;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;

import java.util.List;
import java.util.Optional;

@Service
public class LogService {

    private final ConversationAccess access;
    private final LogHeadRepository heads;
    private final LogSigningKeyRepository keys;
    private final KeyLogTree tree;

    public LogService(ConversationAccess access, LogHeadRepository heads, LogSigningKeyRepository keys,
                      KeyLogTree tree) {
        this.access = access;
        this.heads = heads;
        this.keys = keys;
        this.tree = tree;
    }

    @Transactional(readOnly = true)
    public LogHeadDto head() {
        access.requireEnabled();
        return heads.findFirstByOrderByTreeSizeDesc().map(LogHeadDto::of).orElseThrow(() ->
                new GlobalException(ExceptionIdentifier.LOG_HEAD_NOT_FOUND));
    }

    @Transactional(readOnly = true)
    public LogConsistencyDto consistency(long from, long to) {
        access.requireEnabled();
        long newest = newestSize();
        if (from < 1 || from > to || to > newest) {
            throw new GlobalException(ExceptionIdentifier.INVALID_LOG_RANGE,
                    "The log has signed heads up to size " + newest + ", so " + from + " to " + to
                            + " cannot be proven");
        }
        return new LogConsistencyDto(from, to, tree.consistencyProof(from, to));
    }

    @Transactional(readOnly = true)
    public List<LogKeyDto> keys() {
        access.requireEnabled();
        return keys.findAllByOrderByAddedAtAsc().stream().map(LogKeyDto::of).toList();
    }

    @Transactional(readOnly = true)
    public List<KeyLogEntryDto> withProofs(List<KeyLogEntryDto> entries) {
        Optional<LogHead> head = heads.findFirstByOrderByTreeSizeDesc();
        if (head.isEmpty()) {
            return entries;
        }
        long size = head.get().getTreeSize();
        return entries.stream()
                .map(entry -> entry.leafIndex() != null && entry.leafIndex() < size
                        ? entry.withProof(tree.inclusionProof(entry.leafIndex(), size), size)
                        : entry)
                .toList();
    }

    private long newestSize() {
        return heads.findFirstByOrderByTreeSizeDesc().map(LogHead::getTreeSize).orElse(0L);
    }
}

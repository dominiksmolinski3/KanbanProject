package pl.myproject.kanbanproject2.config;

import org.springframework.data.domain.PageRequest;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;

public record Paging(int page, int size) {

    public static final int DEFAULT_SIZE = 25;

    public static final int MAX_SIZE = 100;

    public static Paging of(Integer page, Integer size, ExceptionIdentifier refusal) {
        int resolvedPage = page == null ? 0 : page;
        int resolvedSize = size == null ? DEFAULT_SIZE : size;
        if (resolvedPage < 0) {
            throw new GlobalException(refusal, "page must not be negative");
        }
        if (resolvedSize < 1 || resolvedSize > MAX_SIZE) {
            throw new GlobalException(refusal, "size must be between 1 and " + MAX_SIZE);
        }
        return new Paging(resolvedPage, resolvedSize);
    }

    public PageRequest request() {
        return PageRequest.of(page, size);
    }
}

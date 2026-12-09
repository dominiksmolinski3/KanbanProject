package pl.myproject.kanbanproject2.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.data.domain.PageRequest;
import pl.myproject.kanbanproject2.exception.ExceptionIdentifier;
import pl.myproject.kanbanproject2.exception.GlobalException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PagingTest {

    @Test
    @DisplayName("a read with no page or size gets the first page of 25")
    void defaults() {
        Paging paging = Paging.of(null, null, ExceptionIdentifier.INVALID_SEARCH);

        assertThat(paging).isEqualTo(new Paging(0, 25));
        assertThat(paging.request()).isEqualTo(PageRequest.of(0, 25));
    }

    @Test
    @DisplayName("the largest allowed size is served as asked")
    void ceiling() {
        assertThat(Paging.of(3, Paging.MAX_SIZE, ExceptionIdentifier.INVALID_SEARCH)).isEqualTo(new Paging(3, 100));
    }

    @ParameterizedTest(name = "page={0} size={1}")
    @CsvSource({"-1,25", "0,0", "0,101", "0,-5"})
    @DisplayName("a page the route will not serve is refused with the caller's identifier, never clamped")
    void refusals(int page, int size) {
        assertThatThrownBy(() -> Paging.of(page, size, ExceptionIdentifier.INVALID_COMMENT_REQUEST))
                .isInstanceOfSatisfying(GlobalException.class, e ->
                        assertThat(e.getIdentifier()).isEqualTo(ExceptionIdentifier.INVALID_COMMENT_REQUEST));
    }
}

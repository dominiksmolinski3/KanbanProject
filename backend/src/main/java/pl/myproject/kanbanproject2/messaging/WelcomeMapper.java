package pl.myproject.kanbanproject2.messaging;

import org.springframework.stereotype.Component;

import java.util.function.Function;

@Component
public class WelcomeMapper implements Function<MlsWelcomeRepository.WaitingWelcome, WelcomeDto> {

    @Override
    public WelcomeDto apply(MlsWelcomeRepository.WaitingWelcome welcome) {
        return new WelcomeDto(welcome.getId(), welcome.getConversationId(), welcome.getSeq(), welcome.getBody());
    }
}

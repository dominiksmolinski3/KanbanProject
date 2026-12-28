package pl.myproject.kanbanproject2.messaging;

import jakarta.transaction.Transactional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
public class MlsWelcomePrune {

    private final MlsWelcomeRepository welcomes;

    public MlsWelcomePrune(MlsWelcomeRepository welcomes) {
        this.welcomes = welcomes;
    }

    @Scheduled(cron = "0 35 * * * *")
    @Transactional
    public void prune() {
        int deleted = welcomes.deleteBodiesNobodyWaitsFor();
        if (deleted > 0) {
            log.info("Pruned {} welcome(s) no device is waiting for", deleted);
        }
    }
}

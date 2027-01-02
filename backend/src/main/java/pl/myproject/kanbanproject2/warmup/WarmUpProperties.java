package pl.myproject.kanbanproject2.warmup;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

@ConfigurationProperties(prefix = "app.warm-up")
public record WarmUpProperties(@DefaultValue("0s") Duration duration) {

    public boolean enabled() {
        return duration.isPositive();
    }
}

package pl.myproject.kanbanproject2.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "app.messaging")
public record MessagingProperties(boolean enabled, String pinKey, String logKey) {

    @ConstructorBinding
    public MessagingProperties(@DefaultValue("true") boolean enabled, @DefaultValue("") String pinKey,
                               @DefaultValue("") String logKey) {
        this.enabled = enabled;
        this.pinKey = pinKey;
        this.logKey = logKey;
    }

    public MessagingProperties(boolean enabled, String pinKey) {
        this(enabled, pinKey, "");
    }
}

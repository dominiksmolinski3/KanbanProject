package pl.myproject.kanbanproject2.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class ScheduledJobsRunOnTheirOwnPoolTest {

    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
            .withUserConfiguration(SchedulingConfiguration.class, Broker.class, Jobs.class);

    @Test
    @DisplayName("a @Scheduled job runs on its own pool, not on the WebSocket broker's scheduler")
    void jobsStayOffTheBrokerScheduler() {
        contextRunner.run(context -> {
            var ticking = context.getBean(TickingJob.class);

            assertThat(ticking.ran.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(ticking.thread).startsWith("scheduling-");
        });
    }

    @Test
    @DisplayName("jobs stuck on a slow provider leave room for the others")
    void slowJobsDoNotHoldUpTheRest() {
        contextRunner.withUserConfiguration(SlowJobs.class).run(context -> {
            var slow = context.getBean(StuckJobs.class);
            try {
                assertThat(slow.stuck.await(5, TimeUnit.SECONDS)).isTrue();

                var ticksWhileStuck = new CountDownLatch(3);
                context.getBean(TickingJob.class).ticks = ticksWhileStuck;
                assertThat(ticksWhileStuck.await(5, TimeUnit.SECONDS)).isTrue();
            } finally {
                slow.release.countDown();
            }
        });
    }

    @Configuration
    @EnableWebSocketMessageBroker
    static class Broker implements WebSocketMessageBrokerConfigurer {
        @Override
        public void registerStompEndpoints(StompEndpointRegistry registry) {
            registry.addEndpoint("/ws");
        }

        @Override
        public void configureMessageBroker(MessageBrokerRegistry registry) {
            registry.enableSimpleBroker("/topic");
        }
    }

    @Configuration
    @EnableScheduling
    static class Jobs {
        @Bean
        TickingJob tickingJob() {
            return new TickingJob();
        }
    }

    @Configuration
    static class SlowJobs {
        @Bean
        StuckJobs stuckJobs() {
            return new StuckJobs();
        }
    }

    static class TickingJob {
        final CountDownLatch ran = new CountDownLatch(1);
        volatile String thread;
        volatile CountDownLatch ticks = new CountDownLatch(1);

        @Scheduled(fixedDelay = 50)
        void tick() {
            thread = Thread.currentThread().getName();
            ran.countDown();
            ticks.countDown();
        }
    }

    static class StuckJobs {
        final CountDownLatch stuck = new CountDownLatch(2);
        final CountDownLatch release = new CountDownLatch(1);

        @Scheduled(fixedDelay = 50)
        void push() throws InterruptedException {
            stuck.countDown();
            release.await();
        }

        @Scheduled(fixedDelay = 50)
        void mail() throws InterruptedException {
            stuck.countDown();
            release.await();
        }
    }
}

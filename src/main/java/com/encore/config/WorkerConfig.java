package com.encore.config;

import com.encore.domain.CountingRules;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Objects the worker needs that Spring cannot create on its own.
 */
@Configuration
public class WorkerConfig {

    /** How long to wait before retrying a ping whose processing failed, in milliseconds. */
    private static final long RETRY_INTERVAL_MILLIS = 1_000;

    /**
     * The counting rules, built from the {@code encore.rules.*} settings.
     *
     * <p>{@link CountingRules} has no Spring annotations, so that the domain package stays free
     * of any framework. Spring creates it here and hands it to the worker.
     */
    @Bean
    public CountingRules countingRules(EncoreProperties props) {
        EncoreProperties.Rules rules = props.rules();
        return new CountingRules(rules.gapMin(), rules.gapMax(), rules.recordExpiry());
    }

    /**
     * What the worker does when processing a ping throws, for example because Redis is down.
     *
     * <p>Spring Kafka's default retries a failing ping 10 times and then skips it, and that ping
     * is never counted. This handler retries the same ping every second, without limit, so
     * counting pauses while Redis is down and resumes from the same ping when it is back (FR-11).
     * The ping's offset is not committed until it succeeds, so a restart also resumes from it.
     *
     * <p>A message that cannot be read as a ping at all is still skipped and logged, because
     * retrying it would never succeed. Spring Boot attaches this handler to the Kafka listener
     * automatically.
     */
    @Bean
    public DefaultErrorHandler kafkaErrorHandler() {
        return new DefaultErrorHandler(new FixedBackOff(RETRY_INTERVAL_MILLIS, FixedBackOff.UNLIMITED_ATTEMPTS));
    }
}

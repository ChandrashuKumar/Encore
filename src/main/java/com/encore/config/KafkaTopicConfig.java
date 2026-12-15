package com.encore.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Describes the {@code pings} topic, so Spring creates it in Kafka when the app starts.
 *
 * <p>If the topic already exists, Spring leaves it as it is. Automatic topic creation is
 * switched off in Kafka, so this is the only place the topic is created.
 */
@Configuration
public class KafkaTopicConfig {

    /**
     * The topic that holds every ping.
     *
     * <p>Spring calls this method once at startup and keeps the result. Spring's Kafka support
     * finds every {@link NewTopic} kept this way and creates any topic that is missing.
     *
     * @param props the {@code encore.*} settings, passed in by Spring.
     * @return the description of the {@code pings} topic.
     */
    @Bean
    public NewTopic pingsTopic(EncoreProperties props) {
        EncoreProperties.Kafka kafka = props.kafka();

        return TopicBuilder.name(kafka.topic())
                .partitions(kafka.partitions())
                // One copy of each message: there is only one Kafka.
                .replicas(1)
                // Delete pings older than the retention (7 days), in milliseconds.
                .config(TopicConfig.RETENTION_MS_CONFIG,
                        String.valueOf(kafka.retention().toMillis()))
                // Kafka stamps each ping with the time it stored it. The worker-lag metric
                // uses this time, so it never depends on the player's clock.
                .config(TopicConfig.MESSAGE_TIMESTAMP_TYPE_CONFIG, "LogAppendTime")
                .build();
    }
}

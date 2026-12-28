package com.encore.worker;

import com.encore.domain.CountingRules;
import com.encore.domain.CreditResult;
import com.encore.domain.Ping;
import com.encore.domain.ViewerRecord;
import com.encore.store.RedisCurveStore;
import com.encore.store.RedisViewerStore;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Reads pings from Kafka, applies the counting rules to each one, and writes the result to Redis.
 *
 * <p>Spring Kafka runs {@link #onPing} on 12 threads, one per partition. Each thread receives its
 * partition's pings one at a time, in order.
 */
@Component
public class PingWorker {

    private final CountingRules rules;
    private final RedisViewerStore viewers;
    private final RedisCurveStore curves;
    private final MeterRegistry registry;

    /** Pings processed, per rule (metric {@code encore.worker.pings}). Only read after startup. */
    private final Map<CreditResult.Rule, Counter> pingsByRule = new EnumMap<>(CreditResult.Rule.class);

    /** The latest lag per partition, in milliseconds (metric {@code encore.worker.lag.seconds}). */
    private final Map<Integer, AtomicLong> lagMillisByPartition = new ConcurrentHashMap<>();

    public PingWorker(CountingRules rules, RedisViewerStore viewers, RedisCurveStore curves,
                      MeterRegistry registry) {
        this.rules = rules;
        this.viewers = viewers;
        this.curves = curves;
        this.registry = registry;
        for (CreditResult.Rule rule : CreditResult.Rule.values()) {
            pingsByRule.put(rule, Counter.builder("encore.worker.pings")
                    .tag("rule", rule.name())
                    .register(registry));
        }
    }

    /**
     * Processes one ping. Spring calls this; nothing in the code calls it directly.
     *
     * <p>If anything here throws, the error handler in {@code WorkerConfig} retries the same ping.
     *
     * @param record the Kafka message: the ping, plus its partition, offset and log timestamp
     * @param ack    used to tell Kafka this ping is done, so it is not delivered again
     */
    @KafkaListener(topics = "${encore.kafka.topic}")
    public void onPing(ConsumerRecord<String, Ping> record, Acknowledgment ack) {
        Ping ping = record.value();
        // The time Kafka stored the ping, not the player's clock.
        long logTimestamp = record.timestamp();

        ViewerRecord previous = viewers.find(ping.videoId(), ping.viewerId());
        CreditResult result = rules.apply(ping, previous, logTimestamp);

        if (result.rule() == CreditResult.Rule.R1) {
            // A retry or a repeat delivery changes nothing, but its position still moves forward.
            curves.saveOffset(record.partition(), record.offset());
        } else {
            curves.applyPing(ping.videoId(), ping.viewerId(), result.seconds(), result.newRecord(),
                    record.partition(), record.offset());
        }

        pingsByRule.get(result.rule()).increment();
        recordLag(record.partition(), logTimestamp);

        // Must stay last: a crash before this line makes Kafka deliver the ping again.
        ack.acknowledge();
    }

    /** Stores how long the ping just processed waited in Kafka, for its partition. */
    private void recordLag(int partition, long logTimestamp) {
        // The first ping of a partition creates its lag holder and the gauge that reads it.
        AtomicLong lag = lagMillisByPartition.computeIfAbsent(partition, p -> {
            AtomicLong value = new AtomicLong();
            Gauge.builder("encore.worker.lag.seconds", value, v -> v.get() / 1000.0)
                    .tag("partition", String.valueOf(p))
                    .register(registry);
            return value;
        });
        lag.set(System.currentTimeMillis() - logTimestamp);
    }
}

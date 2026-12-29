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
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.listener.ConsumerSeekAware;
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
 *
 * <p>{@code ConsumerSeekAware} lets this class move a partition to another position when Kafka gives
 * the partition to a worker thread ({@link #onPartitionsAssigned}); used for recovery after Redis lost
 * the app's data (D-015).
 */
@Component
public class PingWorker implements ConsumerSeekAware {

    private static final Logger log = LoggerFactory.getLogger(PingWorker.class);

    private final CountingRules rules;
    private final RedisViewerStore viewers;
    private final RedisCurveStore redisCurves;
    private final RecoveryOnStartup recovery;
    private final MeterRegistry registry;

    /** Pings processed, per rule (metric {@code encore.worker.pings}). Only read after startup. */
    private final Map<CreditResult.Rule, Counter> pingsByRule = new EnumMap<>(CreditResult.Rule.class);

    /** The latest lag per partition, in milliseconds (metric {@code encore.worker.lag.seconds}). */
    private final Map<Integer, AtomicLong> lagMillisByPartition = new ConcurrentHashMap<>();

    public PingWorker(CountingRules rules, RedisViewerStore viewers, RedisCurveStore redisCurves,
                      RecoveryOnStartup recovery, MeterRegistry registry) {
        this.rules = rules;
        this.viewers = viewers;
        this.redisCurves = redisCurves;
        this.recovery = recovery;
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
            redisCurves.saveOffset(record.partition(), record.offset());
        } else {
            redisCurves.applyPing(ping.videoId(), ping.viewerId(), result.seconds(), result.newRecord(),
                    record.partition(), record.offset());
        }

        pingsByRule.get(result.rule()).increment();
        recordLag(record.partition(), logTimestamp);

        // Must stay last: a crash before this line makes Kafka deliver the ping again.
        ack.acknowledge();
    }

    /**
     * Moves each partition back to the start position from {@link RecoveryOnStartup}, when Redis lost
     * the app's data (D-015). Spring calls this method each time Kafka gives partitions to a worker
     * thread: at app start, and again whenever Kafka gives out the partitions again.
     *
     * @param assignments the partitions now given to this worker thread, each with the position the
     *                    thread would read next if nothing moved the partition
     * @param callback    moves a partition to another position with {@code callback.seek(...)}
     */
    @Override
    public void onPartitionsAssigned(Map<TopicPartition, Long> assignments, ConsumerSeekCallback callback) {
        for (TopicPartition topicPartition : assignments.keySet()) {
            Long start = recovery.takeStartPosition(topicPartition.partition());

            // When start is null, the partition is not moved and continues from the position Kafka saved.
            if (start != null) {
                callback.seek(topicPartition.topic(), topicPartition.partition(), start);
                log.info("Recovery: partition {} starts at {}", topicPartition.partition(), start);
            }
        }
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

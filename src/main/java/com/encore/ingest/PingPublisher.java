package com.encore.ingest;

import com.encore.config.EncoreProperties;
import com.encore.domain.Ping;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.apache.kafka.common.KafkaException;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Sends a ping to Kafka on the partition chosen from its video id and viewer id, and waits
 * for Kafka to confirm, for at most the publish timeout.
 */
@Component
public class PingPublisher {

    private final KafkaTemplate<String, Ping> kafka;
    private final String topic;
    private final int partitions;
    private final boolean spreadEnabled;
    private final int spread;
    private final Duration publishTimeout;

    /** Time spent waiting for Kafka's confirmation (metric {@code encore.ingest.publish}). */
    private final Timer publishTimer;
    /** Publishes that ran out of time (metric {@code encore.ingest.publish.timeout}). */
    private final Counter timeoutCounter;

    public PingPublisher(KafkaTemplate<String, Ping> kafka, EncoreProperties props, MeterRegistry registry) {
        this.kafka = kafka;
        this.topic = props.kafka().topic();
        this.partitions = props.kafka().partitions();
        this.spreadEnabled = props.kafka().keySpread().enabled();
        this.spread = props.kafka().keySpread().buckets();
        this.publishTimeout = props.kafka().publishTimeout();
        this.publishTimer = Timer.builder("encore.ingest.publish").register(registry);
        this.timeoutCounter = Counter.builder("encore.ingest.publish.timeout").register(registry);
    }

    /**
     * Publishes the ping and returns once Kafka has confirmed it.
     *
     * @throws LogUnavailableException if Kafka does not confirm in time or refuses the ping
     */
    public void publish(Ping ping) {
        int bucket = bucket(ping.viewerId());
        int start = startPartition(ping.videoId());
        int partition = spreadEnabled ? (start + bucket) % partitions : start;

        // For debugging only; Kafka does not use it to choose the partition.
        String key = ping.videoId() + ":" + bucket;

        long startNanos = System.nanoTime();

        try {
            CompletableFuture<SendResult<String, Ping>> future = kafka.send(topic, partition, key, ping);
            future.get(publishTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            // Kafka may still store the ping later; the player's retry is then ignored by R1.
            timeoutCounter.increment();
            throw new LogUnavailableException("Kafka did not confirm in time", e);
        } catch (ExecutionException e) {
            throw new LogUnavailableException("Kafka refused the ping", e.getCause());
        } catch (org.springframework.kafka.KafkaException e) {
            // send() found the publish had already failed, for example after max.block.ms with no broker.
            if (e.getCause() instanceof org.apache.kafka.common.errors.TimeoutException) {
                timeoutCounter.increment();
            }
            throw new LogUnavailableException("Kafka is unreachable", e.getCause());
        } catch (KafkaException e) {
            // The Kafka client itself refused the ping, for example when it cannot be turned into JSON.
            throw new LogUnavailableException("Kafka client error", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LogUnavailableException("Interrupted while waiting for Kafka", e);
        } finally {
            publishTimer.record(Duration.ofNanos(System.nanoTime() - startNanos));
        }
    }

    /** The first of this video's consecutive partitions. */
    private int startPartition(String videoId) {
        return Math.floorMod(videoId.hashCode(), partitions);
    }

    /** Which of the video's partitions this viewer always uses, from 0 to spread - 1. */
    private int bucket(String viewerId) {
        return Math.floorMod(viewerId.hashCode(), spread);
    }
}

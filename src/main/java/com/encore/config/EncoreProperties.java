package com.encore.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Every {@code encore.*} setting from {@code application.yml}, as typed values.
 *
 * <p>Spring fills this in at startup. Each record component matches one key: the component
 * {@code gapMin} is the key {@code gap-min}, and a nested record is a nested block. Any value
 * can be overridden with an environment variable, for example {@code ENCORE_RULES_GAP_MIN=9}.
 *
 * <p>Other classes receive this object through their constructor and read values like
 * {@code props.rules().gapMin()}.
 */
@ConfigurationProperties(prefix = "encore")
public record EncoreProperties(
        Rules rules,
        Video video,
        ViewerRecordSettings viewerRecord,
        Curve curve,
        Flush flush,
        Snapshot snapshot,
        Kafka kafka,
        Worker worker,
        Ingest ingest,
        Admission admission
) {

    /**
     * The normal gap range for rule R3, in seconds, both ends included, and how old a viewer
     * record may be (in log time) before it counts as missing.
     */
    public record Rules(int gapMin, int gapMax, Duration recordExpiry) {
    }

    /** The highest accepted position, and the duration of a video that was never registered. */
    public record Video(int maxDurationSeconds) {
    }

    /**
     * How long Redis keeps an unused viewer record before deleting it. This is cleanup only;
     * the counting rules decide expiry themselves, from log time. Named differently from the
     * domain's {@code ViewerRecord} to avoid confusing the two; the key is still
     * {@code viewer-record}.
     */
    public record ViewerRecordSettings(Duration ttl) {
    }

    /** How long a video's counters live in Redis without writes. */
    public record Curve(Duration idleTtl) {
    }

    /** How often counters are copied to PostgreSQL. */
    public record Flush(Duration interval) {
    }

    /** How long a built curve is served, and how many curves are cached per instance. */
    public record Snapshot(Duration ttl, int maxVideos) {
    }

    /** The topic, how it is created, how long ingest waits for Kafka, and how pings are spread. */
    public record Kafka(
            String topic,
            int partitions,
            Duration retention,
            Duration publishTimeout,
            KeySpread keySpread
    ) {
    }

    /**
     * Whether a video's pings are spread over several consecutive partitions or kept on one,
     * and how many partitions the spread covers (at most the partition count).
     */
    public record KeySpread(boolean enabled, int buckets) {
    }

    /** How the worker reads and writes. */
    public record Worker(Batching batching, int batchSize) {
    }

    /** Whether the worker sums increments per batch or sends one command per credited second. */
    public record Batching(boolean enabled) {
    }

    /** The most pings allowed to wait on Kafka at once. */
    public record Ingest(int inflightPermits) {
    }

    /** Whether rate limits are on, and the limit for each tier. */
    public record Admission(boolean enabled, Limits limits) {
    }

    /** Requests allowed per second, per instance, for each tier. */
    public record Limits(int pingWrite, int curveRead, int peaksRead) {
    }
}

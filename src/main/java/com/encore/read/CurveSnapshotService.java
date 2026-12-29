package com.encore.read;

import com.encore.config.EncoreProperties;
import com.encore.store.PostgresCurveStore;
import com.encore.store.RedisCurveStore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/**
 * Builds curves, keeps each one in memory for 60 seconds, and answers every read from that copy.
 *
 * <p>A curve is built from Redis when the video has a {@code loaded:} marker. A curve is built from
 * PostgreSQL when the video has no marker, because Redis may then hold only part of the video's
 * counts, or when the Redis read fails (D-017, FR-11).
 */
@Service
public class CurveSnapshotService {

    private final Cache<String, CurveSnapshot> cache;
    private final RedisCurveStore redisCurves;
    private final PostgresCurveStore postgresCurves;
    private final ObjectMapper mapper;
    private final int duration;

    /**
     * The circuit breaker around the Redis read, set up by the redis-read block in application.yml.
     * When half or more of the last 10 Redis reads failed, the circuit breaker refuses Redis reads for
     * 10 s, so builds go straight to PostgreSQL instead of waiting 50 ms for each Redis timeout.
     */
    private final CircuitBreaker redisBreaker;

    /** Snapshots built from Redis (metric {@code encore.snapshot.builds}). */
    private final Counter redisBuilds;

    /** Snapshots built from PostgreSQL (metric {@code encore.snapshot.builds}). */
    private final Counter postgresBuilds;

    public CurveSnapshotService(Cache<String, CurveSnapshot> cache, RedisCurveStore redisCurves,
                                PostgresCurveStore postgresCurves, ObjectMapper mapper,
                                EncoreProperties props, MeterRegistry registry,
                                CircuitBreakerRegistry breakers) {
        this.cache = cache;
        this.redisCurves = redisCurves;
        this.postgresCurves = postgresCurves;
        this.mapper = mapper;
        // Video lengths are not known yet, so every curve has the maximum length.
        this.duration = props.video().maxDurationSeconds();
        // The Resilience4j library creates CircuitBreakerRegistry, and the name picks the settings.
        this.redisBreaker = breakers.circuitBreaker("redis-read");
        this.redisBuilds = Counter.builder("encore.snapshot.builds")
                .tag("source", "redis")
                .register(registry);
        this.postgresBuilds = Counter.builder("encore.snapshot.builds")
                .tag("source", "postgres")
                .register(registry);
        Gauge.builder("encore.snapshot.age.seconds", cache, CurveSnapshotService::oldestAgeSeconds)
                .register(registry);
    }

    /** The video's current snapshot, built now if the cache does not have one. */
    public CurveSnapshot snapshot(String videoId) {
        // When many requests miss at once, only one builds and the rest wait for its result.
        return cache.get(videoId, this::build);
    }

    /** Reads the counts and prepares the finished response. */
    private CurveSnapshot build(String videoId) {
        // Taken before the read, so the snapshot never claims to be newer than its counts.
        Instant snapshotAt = Instant.now();
        int[] watched = readCounts(videoId);

        CurveResponse response = new CurveResponse(
                videoId, duration, 1, sumIntoBuckets(watched, 1), snapshotAt);
        byte[] json = toJsonBytes(response);
        byte[] gzip = gzip(json);

        return new CurveSnapshot(videoId, watched, snapshotAt, json, gzip);
    }

    /**
     * Reads the video's counts from Redis through the circuit breaker, or from PostgreSQL when the
     * video has no marker or the Redis read fails.
     *
     * @return one count per second, {@code duration} numbers long
     */
    private int[] readCounts(String videoId) {
        int[] watched;

        // A Redis error and a refusal by the open circuit breaker are both RuntimeExceptions.
        try {
            watched = redisBreaker.executeSupplier(() -> readFromRedis(videoId));
        } catch (RuntimeException e) {
            watched = null;
        }

        if (watched != null) {
            redisBuilds.increment();
            return watched;
        }

        // If PostgreSQL is down too, readFromPostgres throws and the read request fails.
        int[] fromPostgres = readFromPostgres(videoId);
        postgresBuilds.increment();
        return fromPostgres;
    }

    /**
     * Reads the video's curve from Redis, when the video has a marker.
     *
     * @return the counts, or {@code null} when the video has no {@code loaded:} marker
     */
    private int[] readFromRedis(String videoId) {
        // Without a marker, Redis may hold only part of the video's counts.
        if (!redisCurves.isLoaded(videoId)) {
            return null;
        }

        // Not caught here, because the circuit breaker must see a Redis error to count the failure.
        return redisCurves.readCurve(videoId, duration);
    }

    /**
     * Reads the video's curve from the PostgreSQL table {@code curve}.
     *
     * @return one count per second, {@code duration} numbers long; zeros for seconds without a row
     */
    private int[] readFromPostgres(String videoId) {
        Map<Integer, Long> rows = postgresCurves.readCurve(videoId);

        // A new array is all zeros, so seconds without a row stay 0.
        int[] watched = new int[duration];
        for (Map.Entry<Integer, Long> row : rows.entrySet()) {
            if (row.getKey() < duration) {
                // toIntExact throws instead of giving a wrong number when a count is too big for an int.
                watched[row.getKey()] = Math.toIntExact(row.getValue());
            }
        }
        return watched;
    }

    /** The curve with its counts added up into buckets of {@code bucketSeconds} seconds. */
    public CurveResponse bucketed(String videoId, int bucketSeconds) {
        CurveSnapshot snapshot = snapshot(videoId);
        long[] buckets = sumIntoBuckets(snapshot.watched(), bucketSeconds);
        return new CurveResponse(videoId, duration, bucketSeconds, buckets, snapshot.snapshotAt());
    }

    /** The {@code n} most watched seconds, highest first. Seconds nobody watched are left out. */
    public PeaksResponse peaks(String videoId, int n) {
        CurveSnapshot snapshot = snapshot(videoId);
        int[] watched = snapshot.watched();

        List<PeaksResponse.Peak> peaks = new ArrayList<>();
        for (int second = 0; second < watched.length; second++) {
            if (watched[second] > 0) {
                peaks.add(new PeaksResponse.Peak(second, watched[second]));
            }
        }

        // The sort keeps equal counts in their original order, so the earlier second comes first.
        peaks.sort(Comparator.comparingInt(PeaksResponse.Peak::watched).reversed());
        List<PeaksResponse.Peak> top = List.copyOf(peaks.subList(0, Math.min(n, peaks.size())));
        return new PeaksResponse(videoId, top, snapshot.snapshotAt());
    }

    /** Adds up every {@code bucketSeconds} neighbouring counts. The last bucket may be shorter. */
    private static long[] sumIntoBuckets(int[] watched, int bucketSeconds) {
        long[] buckets = new long[Math.ceilDiv(watched.length, bucketSeconds)];
        for (int second = 0; second < watched.length; second++) {
            buckets[second / bucketSeconds] += watched[second];
        }
        return buckets;
    }

    /** The age of the oldest snapshot in the cache, or 0 when the cache is empty. */
    private static double oldestAgeSeconds(Cache<String, CurveSnapshot> cache) {
        return cache.asMap().values().stream()
                .mapToDouble(s -> Duration.between(s.snapshotAt(), Instant.now()).toMillis() / 1000.0)
                .max()
                .orElse(0);
    }

    private byte[] toJsonBytes(CurveResponse response) {
        try {
            return mapper.writeValueAsBytes(response);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] gzip(byte[] data) {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        // Closing the gzip stream writes its last bytes, so the result is only read afterwards.
        try (GZIPOutputStream out = new GZIPOutputStream(compressed)) {
            out.write(data);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return compressed.toByteArray();
    }
}

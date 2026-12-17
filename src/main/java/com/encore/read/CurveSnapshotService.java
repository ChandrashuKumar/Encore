package com.encore.read;

import com.encore.config.EncoreProperties;
import com.encore.store.RedisCurveStore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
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
import java.util.zip.GZIPOutputStream;

/**
 * Builds curves from Redis, keeps each one in memory for 60 seconds, and answers every read
 * from that copy.
 */
@Service
public class CurveSnapshotService {

    private final Cache<String, CurveSnapshot> cache;
    private final RedisCurveStore curves;
    private final ObjectMapper mapper;
    private final int duration;

    /** Snapshots built from Redis (metric {@code encore.snapshot.builds}). */
    private final Counter redisBuilds;

    public CurveSnapshotService(Cache<String, CurveSnapshot> cache, RedisCurveStore curves,
                                ObjectMapper mapper, EncoreProperties props, MeterRegistry registry) {
        this.cache = cache;
        this.curves = curves;
        this.mapper = mapper;
        // Video lengths are not known yet, so every curve has the maximum length.
        this.duration = props.video().maxDurationSeconds();
        this.redisBuilds = Counter.builder("encore.snapshot.builds")
                .tag("source", "redis")
                .register(registry);
        Gauge.builder("encore.snapshot.age.seconds", cache, CurveSnapshotService::oldestAgeSeconds)
                .register(registry);
    }

    /** The video's current snapshot, built now if the cache does not have one. */
    public CurveSnapshot snapshot(String videoId) {
        // When many requests miss at once, only one builds and the rest wait for its result.
        return cache.get(videoId, this::build);
    }

    /** Reads the counts from Redis and prepares the finished response. */
    private CurveSnapshot build(String videoId) {
        // Taken before the read, so the snapshot never claims to be newer than its counts.
        Instant snapshotAt = Instant.now();
        int[] watched = curves.readCurve(videoId, duration);

        CurveResponse response = new CurveResponse(
                videoId, duration, 1, sumIntoBuckets(watched, 1), snapshotAt);
        byte[] json = toJsonBytes(response);
        byte[] gzip = gzip(json);

        redisBuilds.increment();
        return new CurveSnapshot(videoId, watched, snapshotAt, json, gzip);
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

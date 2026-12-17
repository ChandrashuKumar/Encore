package com.encore.config;

import com.encore.read.CurveSnapshot;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.binder.cache.CaffeineCacheMetrics;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Creates the in-memory cache that holds one built curve per video.
 */
@Configuration
public class CaffeineConfig {

    /** The curve cache: video id to snapshot. */
    @Bean
    public Cache<String, CurveSnapshot> curveCache(EncoreProperties props, MeterRegistry registry) {
        EncoreProperties.Snapshot settings = props.snapshot();

        Cache<String, CurveSnapshot> cache = Caffeine.newBuilder()
                // Drop a snapshot 60 seconds after it was built, so the next read builds a new one.
                .expireAfterWrite(settings.ttl())
                // Past this many videos, drop the ones least likely to be read again.
                .maximumSize(settings.maxVideos())
                // Count hits and misses, for the metrics below.
                .recordStats()
                .build();

        // Publishes the hit and miss counts at /actuator/prometheus.
        CaffeineCacheMetrics.monitor(registry, cache, "curve-snapshots");
        return cache;
    }
}

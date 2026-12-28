package com.encore.worker;

import com.encore.config.EncoreProperties;
import com.encore.store.PostgresCheckpointStore;
import com.encore.store.RedisCurveStore;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Decides once, when the app starts, whether Redis lost the app's data, and if Redis did, holds the
 * Kafka position that each partition must start from (D-015).
 *
 * <p>Redis lost the app's data when the {@code offsets} hash is missing from Redis while the
 * PostgreSQL table {@code flush_checkpoint} has at least one row. The worker writes the
 * {@code offsets} hash on every ping, and the {@code offsets} hash never expires, so the
 * {@code offsets} hash can only be missing when Redis lost the app's data, or on the very first
 * start of the app, when {@code flush_checkpoint} is also empty.
 *
 * <p>When Redis lost the app's data, every partition starts from the saved position plus 1, the first
 * ping whose counts are not in PostgreSQL. A partition with no row in {@code flush_checkpoint} starts
 * from position 0, because none of the pings of that partition are in PostgreSQL.
 *
 * <p>{@link PingWorker} asks for a partition's start position each time Kafka gives the partition to
 * a worker thread. Only the first ask for each partition, after the app starts, gets the start
 * position. A later ask (when Kafka gives out the partitions again, for example because a second app
 * instance joined) gets {@code null}: by then Redis holds the counts from the pings processed since
 * the app started, and moving back again would count those pings twice.
 */
@Component
public class RecoveryOnStartup {

    private static final Logger log = LoggerFactory.getLogger(RecoveryOnStartup.class);

    private final RedisCurveStore redisCurves;
    private final PostgresCheckpointStore checkpointStore;

    /** The number of partitions of the topic {@code pings} (12). */
    private final int partitions;

    /**
     * For each partition, the position the partition must start from. Empty when Redis did not lose
     * the app's data, so that no partition is moved.
     */
    private final Map<Integer, Long> startPositions = new HashMap<>();

    /**
     * The partitions whose start position has already been handed to {@link PingWorker}. A
     * ConcurrentHashMap-backed set, because the 12 worker threads can ask at the same time.
     */
    private final Set<Integer> handedOut = ConcurrentHashMap.newKeySet();

    public RecoveryOnStartup(RedisCurveStore redisCurves, PostgresCheckpointStore checkpointStore,
                             EncoreProperties props) {
        this.redisCurves = redisCurves;
        this.checkpointStore = checkpointStore;
        this.partitions = props.kafka().partitions();
    }

    /**
     * Decides whether Redis lost the app's data, and fills {@link #startPositions} if Redis did.
     *
     * <p>{@code @PostConstruct} makes Spring call this method once, right after the constructor, while
     * the app starts. {@link PingWorker} receives this class in the PingWorker constructor, so this
     * method has finished before Spring starts reading pings from Kafka.
     */
    @PostConstruct
    void decide() {
        //case-1 - the offsets exist in redis

        if (redisCurves.hasOffsets()) {
            log.info("Recovery: not needed, the offsets hash exists in Redis");
            return;
        }

        //case-2 - offsets dont exist, which means redis data is lost, so read the offsets from postgreSQL

        Map<Integer, Long> saved = checkpointStore.readOffsets();

        // No saved positions means this is the first start of the app, so there is nothing to recover.
        if (saved.isEmpty()) {
            log.info("Recovery: not needed, flush_checkpoint is empty (first start)");
            return;
        }

        //store the saved positions in a hashmap

        // Saved position + 1 is the first ping not in PostgreSQL. A partition with no saved position starts at 0.
        for (int p = 0; p < partitions; p++) {
            Long savedPosition = saved.get(p);
            if (savedPosition == null) {
                startPositions.put(p, 0L);
            } else {
                startPositions.put(p, savedPosition + 1);
            }
        }

        log.info("Recovery: Redis lost the app's data; partitions start at {}", startPositions);
    }

    /**
     * Returns the position the partition must start from, the first time this method is asked about
     * the partition after the app starts. Returns {@code null} on every later ask, and on every ask
     * when Redis did not lose the app's data. {@code null} means: do not move the partition; continue
     * from the position Kafka saved for the consumer group.
     *
     * @param partition the partition number, 0 to 11
     */
    public Long takeStartPosition(int partition) {
        // add returns false when the partition was handed out before, which lets one call both check and record.
        if (!handedOut.add(partition)) {
            return null;
        }

        return startPositions.get(partition);
    }
}

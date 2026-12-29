package com.encore.store;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Every {@code encore.flush.interval} (10 s), copies the counts of every changed video and the
 * position reached in each Kafka partition from Redis to PostgreSQL (D-014).
 *
 * <p>Each run:
 * <ol>
 *   <li>loads every changed video that has no {@code loaded:} marker: adds the video's counts from
 *       PostgreSQL to the video's curve in Redis ({@link RedisCurveStore#loadCurve}, D-015);</li>
 *   <li>reads the counts and the positions from Redis at the same instant ({@link RedisFlushReader#read}).
 *       If a changed video still has no marker, the run copies nothing;</li>
 *   <li>writes both to PostgreSQL in one transaction ({@link PostgresCurveStore},
 *       {@link PostgresCheckpointStore});</li>
 *   <li>after the transaction has committed, deletes {@code dirty:copying}
 *       ({@link RedisFlushReader#finishCopy}).</li>
 * </ol>
 * If any step fails, the run stops, nothing is saved in PostgreSQL, {@code dirty:copying} stays in
 * Redis, and the next run tries again with fresh counts.
 *
 * <p>Metrics: {@code encore.flush.duration} (how long a successful run took) and
 * {@code encore.flush.lag.seconds} (seconds since the last successful run).
 */
@Component
public class FlushJob {

    private static final Logger log = LoggerFactory.getLogger(FlushJob.class);

    private final RedisFlushReader reader;
    private final RedisCurveStore redisCurves;
    private final PostgresCurveStore postgresCurves;
    private final PostgresCheckpointStore checkpointStore;
    private final TransactionTemplate transactions;

    /** Records how long each successful run took (metric {@code encore.flush.duration}). */
    private final Timer duration;

    /**
     * When the last successful run finished, in milliseconds since 1970. Starts at the moment the app
     * starts, so the lag metric counts from then until the first success. An AtomicLong is a long that
     * can be read and written safely from different threads: the scheduler thread writes it, and the
     * thread that serves /actuator/prometheus reads it.
     */
    private final AtomicLong lastSuccessMillis = new AtomicLong(System.currentTimeMillis());

    /**
     * @param transactions Spring's helper for running code inside one PostgreSQL transaction. Spring
     *                     Boot creates it automatically, because spring-boot-starter-jdbc is present.
     * @param registry     where metrics are registered, so that /actuator/prometheus shows them
     */
    public FlushJob(RedisFlushReader reader, RedisCurveStore redisCurves, PostgresCurveStore postgresCurves,
                    PostgresCheckpointStore checkpointStore, TransactionTemplate transactions,
                    MeterRegistry registry) {
        this.reader = reader;
        this.redisCurves = redisCurves;
        this.postgresCurves = postgresCurves;
        this.checkpointStore = checkpointStore;
        this.transactions = transactions;
        this.duration = Timer.builder("encore.flush.duration").register(registry);
        // The gauge calls this function each time the metric is read, so it is always current.
        Gauge.builder("encore.flush.lag.seconds", lastSuccessMillis,
                        last -> (System.currentTimeMillis() - last.get()) / 1000.0)
                .register(registry);
    }

    /**
     * One run. Spring calls this; nothing in the code calls it directly. {@code fixedDelayString} waits
     * the interval after a run has finished before starting the next, so two runs never overlap. It
     * only works when {@code @EnableScheduling} is on {@code EncoreApplication}.
     */
    @Scheduled(fixedDelayString = "${encore.flush.interval}")
    public void flush() {
        long startNanos = System.nanoTime();

        try {
            // Load every changed video without a marker: add the video's counts from PostgreSQL to
            // the video's curve in Redis. The loads are outside the PostgreSQL transaction below,
            // because the loads only read PostgreSQL, and the loads in Redis stay correct even if the
            // rest of this run fails. A new video gets a marker with no counts added.
            for (String videoId : reader.unloadedChangedVideos()) {
                if (redisCurves.loadCurve(videoId, postgresCurves.readCurve(videoId))) {
                    log.info("Loaded {} from PostgreSQL", videoId);
                }
            }

            // One read: the counts and the positions come from the same instant.
            FlushSnapshot snapshot = reader.read();

            // null: a video got the video's first credit after the loads above, so the video has no
            // marker yet. The script changed nothing; the next run loads the video and copies.
            // The metrics below are not recorded, because this run copied nothing.
            if (snapshot == null) {
                log.info("A changed video is not loaded yet; copying on the next run");
                return;
            }

            // Both writes commit together, or neither does.
            transactions.executeWithoutResult(status -> {
                postgresCurves.writeCurves(snapshot.curves());
                checkpointStore.writeOffsets(snapshot.offsets());
            });

            // Only after the commit: if the commit failed, dirty:copying must stay for the next run.
            reader.finishCopy();

            duration.record(System.nanoTime() - startNanos, TimeUnit.NANOSECONDS);
            lastSuccessMillis.set(System.currentTimeMillis());
        } catch (RuntimeException e) {
            // One line per failed run, instead of a full error every 10 s while a store is down.
            log.warn("Flush failed, will retry next run: {}", e.toString());
        }
    }
}
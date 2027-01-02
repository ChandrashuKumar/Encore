package com.encore.recount;

import ch.qos.logback.classic.Level;
import com.encore.domain.CountingRules;
import com.encore.domain.CreditResult;
import com.encore.domain.Ping;
import com.encore.domain.ViewerRecord;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.lettuce.core.KeyScanCursor;
import io.lettuce.core.RedisClient;
import io.lettuce.core.ScanArgs;
import io.lettuce.core.ScanCursor;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.api.sync.RedisCommands;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The recount tool (T-3, NFR-5). Reads every ping in Kafka, applies {@link CountingRules} to each
 * ping in partition order, and compares the resulting curves with Redis and with PostgreSQL.
 *
 * <p>The tool reads Kafka with {@code assign()} and no consumer group, and never saves a position,
 * so the worker's saved positions in the consumer group {@code encore-worker} do not change.
 *
 * <p>Connection settings come from environment variables, with defaults for the ports that
 * docker-compose.yml publishes on this machine: RECOUNT_KAFKA (localhost:9094), RECOUNT_REDIS
 * (redis://localhost:6379), RECOUNT_POSTGRES (jdbc:postgresql://localhost:5433/encore).
 *
 * <p>Exit code 0 means VERDICT PASS, 1 means VERDICT FAIL.
 */
public class RecountMain {

    private static final String TOPIC = "pings";
    private static final int MAX_MISMATCH_LINES = 20;

    // The same values as encore.rules.* in application.yml.
    private static final CountingRules RULES = new CountingRules(8, 12, Duration.ofHours(1));

    public static void main(String[] args) throws Exception {
        // Kafka's client logs every connection step at DEBUG without this line.
        ((ch.qos.logback.classic.Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME))
                .setLevel(Level.WARN);

        String kafka = env("RECOUNT_KAFKA", "localhost:9094");
        String redisUri = env("RECOUNT_REDIS", "redis://localhost:6379");
        String postgresUrl = env("RECOUNT_POSTGRES", "jdbc:postgresql://localhost:5433/encore");

        Map<String, Map<Integer, Long>> recount = new HashMap<>();
        long pings = recountFromKafka(kafka, recount);
        Map<String, Map<Integer, Long>> redis = readRedis(redisUri);

        Map<String, Map<Integer, Long>> postgres = new HashMap<>();
        long lagSeconds = readPostgres(postgresUrl, postgres);

        TreeSet<String> videos = new TreeSet<>(recount.keySet());
        videos.addAll(redis.keySet());
        videos.addAll(postgres.keySet());

        List<String> mismatchLines = new ArrayList<>();
        long secondsCompared = 0;
        long redisMismatches = 0;
        long postgresMismatches = 0;

        for (String videoId : videos) {
            Map<Integer, Long> fromRecount = recount.getOrDefault(videoId, Map.of());
            Map<Integer, Long> fromRedis = redis.getOrDefault(videoId, Map.of());
            Map<Integer, Long> fromPostgres = postgres.getOrDefault(videoId, Map.of());

            // Every second that has a count in any of the three. Every other second is 0 in all three.
            TreeSet<Integer> seconds = new TreeSet<>(fromRecount.keySet());
            seconds.addAll(fromRedis.keySet());
            seconds.addAll(fromPostgres.keySet());

            for (int second : seconds) {
                secondsCompared++;
                long expected = fromRecount.getOrDefault(second, 0L);
                long inRedis = fromRedis.getOrDefault(second, 0L);
                long inPostgres = fromPostgres.getOrDefault(second, 0L);
                if (inRedis != expected) {
                    redisMismatches++;
                    addMismatch(mismatchLines, "redis", videoId, second, expected, inRedis);
                }
                if (inPostgres != expected) {
                    postgresMismatches++;
                    addMismatch(mismatchLines, "postgres", videoId, second, expected, inPostgres);
                }
            }
        }

        boolean pass = redisMismatches == 0 && postgresMismatches == 0;
        System.out.printf("RECOUNT videos=%d pings=%d seconds_compared=%d%n", videos.size(), pings, secondsCompared);
        System.out.printf("REDIS mismatches=%d%n", redisMismatches);
        System.out.printf("POSTGRES mismatches=%d lag_seconds=%d%n", postgresMismatches, lagSeconds);
        System.out.println("VERDICT " + (pass ? "PASS" : "FAIL"));
        mismatchLines.forEach(System.out::println);
        System.exit(pass ? 0 : 1);
    }

    /**
     * Reads every partition of the topic from position 0 up to the end positions taken when the tool
     * starts, and adds the credited seconds of every ping to {@code counts}.
     *
     * @return the number of pings read
     */
    private static long recountFromKafka(String bootstrap, Map<String, Map<Integer, Long>> counts) {
        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrap);
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "5000");
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());

        ObjectMapper json = new ObjectMapper();
        // Key "videoId viewerId": one viewer record per viewer and video, as viewer:{v}:{viewer} in Redis.
        Map<String, ViewerRecord> viewers = new HashMap<>();
        long pings = 0;

        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            List<TopicPartition> partitions = new ArrayList<>();
            for (PartitionInfo info : consumer.partitionsFor(TOPIC)) {
                partitions.add(new TopicPartition(TOPIC, info.partition()));
            }
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);

            // Pings that arrive after this moment are left out, so the tool always finishes.
            Map<TopicPartition, Long> endPositions = consumer.endOffsets(partitions);

            while (!reachedEnd(consumer, endPositions)) {
                ConsumerRecords<String, String> batch = consumer.poll(Duration.ofMillis(500));
                for (ConsumerRecord<String, String> record : batch) {
                    TopicPartition partition = new TopicPartition(record.topic(), record.partition());
                    if (record.offset() >= endPositions.get(partition)) {
                        continue;
                    }
                    Ping ping;
                    try {
                        ping = json.readValue(record.value(), Ping.class);
                    } catch (Exception e) {
                        // The worker skips a message it cannot read, so the recount skips it too.
                        continue;
                    }
                    pings++;

                    String viewerKey = ping.videoId() + " " + ping.viewerId();
                    CreditResult result = RULES.apply(ping, viewers.get(viewerKey), record.timestamp());
                    viewers.put(viewerKey, result.newRecord());

                    Map<Integer, Long> curve = counts.computeIfAbsent(ping.videoId(), v -> new HashMap<>());
                    for (int second : result.seconds()) {
                        curve.merge(second, 1L, Long::sum);
                    }
                }
            }
        }
        return pings;
    }

    private static boolean reachedEnd(KafkaConsumer<String, String> consumer, Map<TopicPartition, Long> endPositions) {
        for (Map.Entry<TopicPartition, Long> entry : endPositions.entrySet()) {
            if (consumer.position(entry.getKey()) < entry.getValue()) {
                return false;
            }
        }
        return true;
    }

    /** Reads every curve:{videoId} hash in Redis. */
    private static Map<String, Map<Integer, Long>> readRedis(String uri) {
        Map<String, Map<Integer, Long>> curves = new HashMap<>();
        RedisClient client = RedisClient.create(uri);
        try (StatefulRedisConnection<String, String> connection = client.connect()) {
            RedisCommands<String, String> redis = connection.sync();
            ScanCursor cursor = ScanCursor.INITIAL;
            do {
                KeyScanCursor<String> page = redis.scan(cursor, ScanArgs.Builder.matches("curve:*").limit(500));
                for (String key : page.getKeys()) {
                    Map<Integer, Long> curve = new HashMap<>();
                    redis.hgetall(key).forEach((second, count) ->
                            curve.put(Integer.parseInt(second), Long.parseLong(count)));
                    curves.put(key.substring("curve:".length()), curve);
                }
                cursor = page;
            } while (!cursor.isFinished());
        } finally {
            client.shutdown();
        }
        return curves;
    }

    /**
     * Reads the curve table into {@code curves}.
     *
     * @return the seconds since the last successful FlushJob copy, or -1 when flush_checkpoint is empty
     */
    private static long readPostgres(String url, Map<String, Map<Integer, Long>> curves) throws Exception {
        try (Connection db = DriverManager.getConnection(url, "encore", "encore")) {
            try (PreparedStatement query = db.prepareStatement("select video_id, second, watched from curve");
                 ResultSet rows = query.executeQuery()) {
                while (rows.next()) {
                    curves.computeIfAbsent(rows.getString("video_id"), v -> new TreeMap<>())
                            .put(rows.getInt("second"), rows.getLong("watched"));
                }
            }
            try (PreparedStatement query = db.prepareStatement(
                    "select extract(epoch from now() - max(flushed_at)) from flush_checkpoint");
                 ResultSet rows = query.executeQuery()) {
                rows.next();
                double seconds = rows.getDouble(1);
                return rows.wasNull() ? -1 : Math.round(seconds);
            }
        }
    }

    private static void addMismatch(List<String> lines, String store, String videoId, int second,
                                    long expected, long actual) {
        if (lines.size() < MAX_MISMATCH_LINES) {
            lines.add(String.format("MISMATCH store=%s video=%s second=%d recount=%d store_value=%d",
                    store, videoId, second, expected, actual));
        }
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}

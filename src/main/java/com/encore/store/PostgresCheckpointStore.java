package com.encore.store;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads and writes the PostgreSQL table {@code flush_checkpoint}: for each Kafka partition, the position
 * of the last ping whose effects are included in the {@code curve} table (D-014). The table holds at
 * most one row per partition; each write replaces that partition's row.
 *
 * <p>This class does not start or end a transaction itself. {@link FlushJob} calls it inside its own
 * transaction, together with {@link PostgresCurveStore}, so that the counts and the positions are
 * saved together or not at all.
 */
@Component
public class PostgresCheckpointStore {

    private final JdbcTemplate jdbc;

    public PostgresCheckpointStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Reads every row of {@code flush_checkpoint}. Called once, when the app starts, by
     * {@code RecoveryOnStartup} (D-015).
     *
     * @return for each partition that has a row, the saved position, for example {3 -> 1000, 10 -> 5};
     *         an empty map when the table has no rows
     */
    public Map<Integer, Long> readOffsets() {
        // The table has at most 12 rows, one per partition.
        String sql = "select partition, kafka_offset from flush_checkpoint";

        List<Map.Entry<Integer, Long>> rows = jdbc.query(sql,
                (rs, rowNum) -> Map.entry(rs.getInt("partition"), rs.getLong("kafka_offset")));

        Map<Integer, Long> offsets = new HashMap<>();
        for (Map.Entry<Integer, Long> row : rows) {
            offsets.put(row.getKey(), row.getValue());
        }
        return offsets;
    }

    /**
     * Saves the given positions. A partition with no row yet gets a new row; a partition that already
     * has one gets its {@code kafka_offset} replaced. Partitions not in the map keep their row as it is.
     *
     * @param offsets for each partition number, the position of its last included ping. Example:
     *                {0 -> 48210, 1 -> 47995}
     */
    public void writeOffsets(Map<Integer, Long> offsets) {
        String sql = """
                insert into flush_checkpoint (partition, kafka_offset, flushed_at)
                values (?, ?, now())
                on conflict (partition) do update
                    set kafka_offset = excluded.kafka_offset, flushed_at = now()
                """;

        // One row per partition, with the values in the order of the ? placeholders.
        List<Object[]> rows = new ArrayList<>();
        for (Map.Entry<Integer, Long> partition : offsets.entrySet()) {
            rows.add(new Object[] {partition.getKey(), partition.getValue()});
        }

        jdbc.batchUpdate(sql, rows);
    }
}

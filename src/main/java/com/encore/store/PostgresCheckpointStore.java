package com.encore.store;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Writes into the PostgreSQL table {@code flush_checkpoint}, for each Kafka partition, the position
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

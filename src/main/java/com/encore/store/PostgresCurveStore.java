package com.encore.store;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads and writes the counts of each video in the PostgreSQL table {@code curve}, one row per
 * (video, second) (D-014).
 *
 * <p>This class does not start or end a transaction itself. {@link FlushJob} calls it inside its own
 * transaction, together with {@link PostgresCheckpointStore}, so that the counts and the positions
 * are saved together or not at all.
 */
@Component
public class PostgresCurveStore {

    private final JdbcTemplate jdbc;

    /**
     * @param jdbc Spring's class for running SQL. Spring Boot creates it from the
     *             {@code spring.datasource} settings in {@code application.yml}. It is used here
     *             instead of {@code JdbcClient} because only {@code JdbcTemplate} can send many rows
     *             in one call ({@code batchUpdate}).
     */
    public PostgresCurveStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Reads a video's counts from the {@code curve} table.
     *
     * @return second to watched count, for every second of the video that has a row in the table;
     *         an empty map when the video has no rows in the table
     */
    public Map<Integer, Long> readCurve(String videoId) {
        // The primary key (video_id, second) works as an index, so PostgreSQL reads only the rows
        // whose video_id equals the given videoId.
        String sql = "select second, watched from curve where video_id = ?";

        // The row mapper turns each row into one pair of second and watched count.
        List<Map.Entry<Integer, Long>> rows = jdbc.query(sql,
                (rs, rowNum) -> Map.entry(rs.getInt("second"), rs.getLong("watched")),
                videoId);

        Map<Integer, Long> counts = new HashMap<>();
        for (Map.Entry<Integer, Long> row : rows) {
            counts.put(row.getKey(), row.getValue());
        }
        return counts;
    }

    /**
     * Saves the given counts. A (video, second) that has no row yet gets a new row; one that already
     * has a row gets its {@code watched} replaced with the new count.
     *
     * @param curves for each video id, its counts: second to watched count. Example:
     *               {"vid-1" -> {20 -> 150, 21 -> 148}}
     */
    public void writeCurves(Map<String, Map<Integer, Long>> curves) {
        // Redis holds the full count, so an existing row's count is replaced, not added to.
        String sql = """
                insert into curve (video_id, second, watched, updated_at)
                values (?, ?, ?, now())
                on conflict (video_id, second) do update
                    set watched = excluded.watched, updated_at = now()
                """;

        // One row per (video, second), with the values in the order of the ? placeholders.
        List<Object[]> rows = new ArrayList<>();
        for (Map.Entry<String, Map<Integer, Long>> video : curves.entrySet()) {
            String videoId = video.getKey();
            for (Map.Entry<Integer, Long> second : video.getValue().entrySet()) {
                rows.add(new Object[] {videoId, second.getKey(), second.getValue()});
            }
        }

        jdbc.batchUpdate(sql, rows);
    }
}

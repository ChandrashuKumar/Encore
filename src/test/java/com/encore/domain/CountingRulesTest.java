package com.encore.domain;

import com.encore.domain.CreditResult.Rule;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;


import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the counting rules.
 *
 * <p>Every test follows the same three steps: build the input (arrange), call
 * {@code rules.apply(...)} (act), and compare the result with what the rules say should
 * happen (assert).
 */
class CountingRulesTest {

    /** One hour, the viewer record expiry. */
    private static final Duration EXPIRY = Duration.ofHours(1);

    /** The function under test, with the normal gap range of 8 to 12 seconds. */
    private final CountingRules rules = new CountingRules(8, 12, EXPIRY);

    /** A fixed log time, so the expected records are easy to write. */
    private static final long LOG_TS = 1_767_206_400_000L;

    /** The session used by every test that does not care about sessions. */
    private static final String SESSION = "s-1";

    /** A ping from viewer "u-1" on video "vid-1", in session SESSION. */
    private static Ping ping(int position, int sequence) {
        return ping(SESSION, position, sequence);
    }

    /** A ping from viewer "u-1" on video "vid-1", in the given session. */
    private static Ping ping(String session, int position, int sequence) {
        return new Ping("u-1", session, "vid-1", position, sequence, 0L);
    }

    /** A viewer record in session SESSION, stamped with LOG_TS. */
    private static ViewerRecord record(int pos, int seq) {
        return record(SESSION, pos, seq);
    }

    /** A viewer record in the given session, stamped with LOG_TS. */
    private static ViewerRecord record(String session, int pos, int seq) {
        return new ViewerRecord(session, pos, seq, LOG_TS);
    }

    /** The seconds from {@code from} up to but not including {@code toExclusive}. */
    private static List<Integer> range(int from, int toExclusive) {
        return IntStream.range(from, toExclusive).boxed().toList();
    }

    @Test
    void r2_firstPingWithNoRecord_creditsNothingAndSavesPosition() {
        Ping first = ping(10, 1);

        CreditResult result = rules.apply(first, null, LOG_TS);

        assertEquals(Rule.R2, result.rule());
        assertTrue(result.seconds().isEmpty());
        assertEquals(record(10, 1), result.newRecord());
    }

    @Test
    void r3_normalGapOf10_creditsFromOldPositionUpToButNotIncludingNew() {
        ViewerRecord previous = record(20, 2);

        CreditResult result = rules.apply(ping(30, 3), previous, LOG_TS);

        assertEquals(Rule.R3, result.rule());
        assertEquals(range(20, 30), result.seconds());   // 20, 21, ..., 29
        assertEquals(record(30, 3), result.newRecord());
    }

    @Test
    void gapOf8_isTheLowestNormalGap_r3() {
        CreditResult result = rules.apply(ping(28, 3), record(20, 2), LOG_TS);

        assertEquals(Rule.R3, result.rule());
        assertEquals(range(20, 28), result.seconds());
        assertEquals(record(28, 3), result.newRecord());
    }

    @Test
    void r1_retryWithSameSequence_isIgnored() {
        Ping retry = ping(20,2);

        ViewerRecord previous = record(20,2);

        CreditResult result = rules.apply(retry, previous, LOG_TS);

        assertEquals(Rule.R1, result.rule());
        assertTrue(result.seconds().isEmpty());
        assertEquals(previous, result.newRecord());

    }

    @Test
    void r1_lowerSequence_isIgnoredEvenWithANormalGap() {
        ViewerRecord previous = record(20,7);

        CreditResult result = rules.apply(ping(30,6), previous, LOG_TS);

        assertEquals(Rule.R1, result.rule());
        assertTrue(result.seconds().isEmpty());
        assertEquals(previous, result.newRecord());

    }

    @Test
    void r4_forwardSkip_creditsNothingButSavesNewPosition() {
        CreditResult result = rules.apply(ping(40,6), record(20,5), LOG_TS);

        ViewerRecord updated = record(40,6);

        assertEquals(Rule.R4, result.rule());
        assertTrue(result.seconds().isEmpty());
        assertEquals(updated, result.newRecord());

    }

    @Test
    void gapOf12_isTheHighestNormalGap_r3() {
        CreditResult result = rules.apply(ping(32, 3), record(20, 2), LOG_TS);

        assertEquals(Rule.R3, result.rule());
        assertEquals(range(20, 32), result.seconds());   // 20, 21, ..., 31
        assertEquals(record(32, 3), result.newRecord());
    }

    @Test
    void gapOf7_isJustBelowNormal_r4() {
        CreditResult result = rules.apply(ping(27, 3), record(20, 2), LOG_TS);

        assertEquals(Rule.R4, result.rule());
        assertTrue(result.seconds().isEmpty());
        assertEquals(record(27, 3), result.newRecord());
    }

    @Test
    void gapOf13_isJustAboveNormal_r4() {
        CreditResult result = rules.apply(ping(33, 3), record(20, 2), LOG_TS);

        assertEquals(Rule.R4, result.rule());
        assertTrue(result.seconds().isEmpty());
        assertEquals(record(33, 3), result.newRecord());
    }

    @Test
    void negativeGap_rewind_r4() {
        CreditResult result = rules.apply(ping(20, 4), record(30, 3), LOG_TS);

        assertEquals(Rule.R4, result.rule());
        assertTrue(result.seconds().isEmpty());
        assertEquals(record(20, 4), result.newRecord());
    }

    @Test
    void zeroGap_pause_r4() {
        ViewerRecord previous = record(40,5);
        CreditResult result = rules.apply(ping(40,6), previous, LOG_TS);

        assertEquals(Rule.R4, result.rule());
        assertTrue(result.seconds().isEmpty());
        assertEquals(record(40,6), result.newRecord());

    }

    @Test
    void workedExampleFromSpec_everyRowAndTheFinalCurve() {
        // Plays the worked example from FR-3: one viewer, eight pings, in order. Each ping's
        // newRecord becomes the "previous" for the next ping, just like in the worker.

        ViewerRecord current = null;

        Map<Integer, Integer> watched = new HashMap<>();

        List<Ping> pings = List.of(
            ping(10, 1), ping(20, 2), ping(20, 2), ping(30, 3),
            ping(20, 4), ping(30, 5), ping(300, 6), ping(310, 7)
        );

        List<Rule> expectedRules = List.of(
            Rule.R2, Rule.R3, Rule.R1, Rule.R3,
            Rule.R4, Rule.R3, Rule.R4, Rule.R3
        );

        for(int i=0;i<pings.size();i++){
            CreditResult result = rules.apply(pings.get(i), current, LOG_TS);

            assertEquals(expectedRules.get(i), result.rule(), "row " + (i+1));

            for(int s: result.seconds()){
                watched.merge(s,1,Integer::sum);
            }

            current = result.newRecord();
        }

        Map<Integer, Integer> expected = new HashMap<>();

        for(int s: range(10,20)) expected.put(s,1);

        for(int s: range(20,30)) expected.put(s,2);

        for(int s: range(300,310)) expected.put(s,1);


        assertEquals(expected, watched);

    }

    @Test
    void newSession_withLowerSequence_isR2_notIgnored() {
        // The viewer closed the app at sequence 57, then reopened the same video.
        ViewerRecord previous = record("s-1", 570, 57);

        CreditResult result = rules.apply(ping("s-2", 10, 1), previous, LOG_TS);

        assertEquals(Rule.R2, result.rule());
        assertTrue(result.seconds().isEmpty());
        assertEquals(record("s-2", 10, 1), result.newRecord());
    }

    @Test
    void newSession_secondPing_isCredited() {
        CreditResult result = rules.apply(ping("s-2", 20, 2), record("s-2", 10, 1), LOG_TS);

        assertEquals(Rule.R3, result.rule());
        assertEquals(range(10, 20), result.seconds());
        assertEquals(record("s-2", 20, 2), result.newRecord());
    }

    @Test
    void lateRetryFromOldSession_isR2_andNeverCredits() {
        // A retry from session s-1 arrives after session s-2 has started.
        CreditResult late = rules.apply(ping("s-1", 580, 58), record("s-2", 20, 2), LOG_TS);

        assertEquals(Rule.R2, late.rule());
        assertTrue(late.seconds().isEmpty());

        // The next s-2 ping is compared with the old-session record, so it also starts over.
        // This loses one stretch, but nothing is ever counted twice.
        CreditResult next = rules.apply(ping("s-2", 30, 3), late.newRecord(), LOG_TS);

        assertEquals(Rule.R2, next.rule());
        assertTrue(next.seconds().isEmpty());
        assertEquals(record("s-2", 30, 3), next.newRecord());
    }

    @Test
    void recordExactlyOneHourOld_isStillValid_r3() {
        // The record was written at LOG_TS; this ping enters the log exactly 1 hour later.
        long oneHourLater = LOG_TS + EXPIRY.toMillis();

        CreditResult result = rules.apply(ping(30, 3), record(20, 2), oneHourLater);

        assertEquals(Rule.R3, result.rule());
        assertEquals(range(20, 30), result.seconds());
        assertEquals(new ViewerRecord(SESSION, 30, 3, oneHourLater), result.newRecord());
    }

    @Test
    void recordJustOverOneHourOld_isExpired_r2() {
        long justOver = LOG_TS + EXPIRY.toMillis() + 1;

        CreditResult result = rules.apply(ping(30, 3), record(20, 2), justOver);

        assertEquals(Rule.R2, result.rule());
        assertTrue(result.seconds().isEmpty());
        assertEquals(new ViewerRecord(SESSION, 30, 3, justOver), result.newRecord());
    }

    @Test
    void retryArrivingAfterExpiry_isR2_andNeverCredits() {
        // A retry with the same sequence, but stored in the log more than an hour later.
        long late = LOG_TS + EXPIRY.toMillis() + 1;

        CreditResult result = rules.apply(ping(20, 2), record(20, 2), late);

        assertEquals(Rule.R2, result.rule());
        assertTrue(result.seconds().isEmpty());
    }

    @Test
    void twoSessionsOfTheSameVideo_bothAreCounted() {
        // Session s-1 watches 10 to 30, the viewer reopens the video, and session s-2 watches
        // 10 to 30 again. Without session ids, every s-2 ping would be ignored by R1.
        ViewerRecord current = null;

        Map<Integer, Integer> watched = new HashMap<>();

        List<Ping> pings = List.of(
            ping("s-1", 10, 1), ping("s-1", 20, 2), ping("s-1", 30, 3),
            ping("s-2", 10, 1), ping("s-2", 20, 2), ping("s-2", 30, 3)
        );

        List<Rule> expectedRules = List.of(
            Rule.R2, Rule.R3, Rule.R3,
            Rule.R2, Rule.R3, Rule.R3
        );

        for(int i=0;i<pings.size();i++){
            CreditResult result = rules.apply(pings.get(i), current, LOG_TS);

            assertEquals(expectedRules.get(i), result.rule(), "ping " + (i+1));

            for(int s: result.seconds()){
                watched.merge(s,1,Integer::sum);
            }

            current = result.newRecord();
        }

        Map<Integer, Integer> expected = new HashMap<>();

        for(int s: range(10,30)) expected.put(s,2);

        assertEquals(expected, watched);
    }
}

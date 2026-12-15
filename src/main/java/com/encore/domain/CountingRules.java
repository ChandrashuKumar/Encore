package com.encore.domain;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * The counting rules: decides, for one ping, which seconds to credit and what to remember.
 */
public class CountingRules {

    /** The smallest gap, in seconds, that still counts as normal viewing. */
    private final int gapMin;

    /** The largest gap, in seconds, that still counts as normal viewing. */
    private final int gapMax;

    /** How old a record may be, in milliseconds of log time, before it counts as missing. */
    private final long recordExpiryMillis;

    /**
     * @param gapMin       the smallest normal gap, inclusive.
     * @param gapMax       the largest normal gap, inclusive.
     * @param recordExpiry how long after its last ping a record still counts, in log time.
     */
    public CountingRules(int gapMin, int gapMax, Duration recordExpiry) {
        this.gapMin = gapMin;
        this.gapMax = gapMax;
        this.recordExpiryMillis = recordExpiry.toMillis();
    }

    /**
     * Applies the counting rules to one ping.
     *
     * @param ping         the ping to process.
     * @param previous     the viewer's record from the last accepted ping, or {@code null}
     *                     if this viewer has no record for this video.
     * @param logTimestamp the time the ping entered the log, in milliseconds since the epoch.
     * @return the rule that applied, the seconds to credit, and the record to save.
     */
    public CreditResult apply(Ping ping, ViewerRecord previous, long logTimestamp) {

        ViewerRecord updated = new ViewerRecord(ping.sessionId(), ping.position(), ping.sequence(), logTimestamp);

        // A record whose last ping entered the log more than the expiry before this one counts
        // as missing. Log time, not the clock, so a recount of the log decides the same way.
        boolean expired = previous != null && logTimestamp - previous.ts() > recordExpiryMillis;

        // A missing or expired record, or a ping from a different session, starts over (R2).
        // This must come before the R1 check: a new session restarts its sequence at 1, which
        // must not be compared with the old one.
        if(previous==null || expired || !ping.sessionId().equals(previous.sessionId())){
            return new CreditResult(CreditResult.Rule.R2, List.of(), updated);
        }

        if(ping.sequence() <= previous.seq()){
            return new CreditResult(CreditResult.Rule.R1, List.of(), previous);
        }

        int gap = ping.position() - previous.pos();

        if(gap>=gapMin && gap<=gapMax){
            List<Integer> seconds = new ArrayList<>();
            for(int s=previous.pos(); s< ping.position(); s++){
                seconds.add(s);
            }

            return new CreditResult(CreditResult.Rule.R3, seconds, updated);
        }

        return new CreditResult(CreditResult.Rule.R4, List.of(), updated);

    }
}

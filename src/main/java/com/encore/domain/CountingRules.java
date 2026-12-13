package com.encore.domain;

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

    /**
     * @param gapMin the smallest normal gap, inclusive.
     * @param gapMax the largest normal gap, inclusive.
     */
    public CountingRules(int gapMin, int gapMax) {
        this.gapMin = gapMin;
        this.gapMax = gapMax;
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

        ViewerRecord updated = new ViewerRecord(ping.position(), ping.sequence(), logTimestamp);

        if(previous==null){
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

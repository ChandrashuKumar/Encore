package com.encore.domain;

import java.util.List;

/**
 * What the counting rules decided for one ping.
 *
 * @param rule      the rule that applied to this ping.
 * @param seconds   the seconds to credit, in increasing order. 
 * @param newRecord the updated viewer record to save. 
 */
public record CreditResult(
        Rule rule,
        List<Integer> seconds,
        ViewerRecord newRecord
) {

    /**
     * Makes an unchangeable copy of the list, so nobody can change the seconds after
     * the result has been created.
     */
    public CreditResult {
        seconds = List.copyOf(seconds);
    }

    /** The four counting rules. Exactly one of them applies to each ping. */
    public enum Rule {
        /** The sequence is not newer than the last one seen: a retry or re-delivery. Ignored. */
        R1,
        /** No record exists for this viewer and video: the first ping. Nothing is credited. */
        R2,
        /** The gap is normal (8 to 12 seconds): the seconds in between are credited. */
        R3,
        /** Any other gap (a skip, a rewind, or no movement). Nothing is credited. */
        R4
    }
}

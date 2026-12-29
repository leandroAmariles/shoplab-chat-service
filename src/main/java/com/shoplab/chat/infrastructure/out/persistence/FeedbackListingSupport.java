package com.shoplab.chat.infrastructure.out.persistence;

import java.util.Locale;

/** The figures of the feedback listing that do not depend on how the rows are read, shared by both adapters. */
public final class FeedbackListingSupport {

    private FeedbackListingSupport() {
    }

    /** Items that match the promotion filter: all of them when there is none. */
    public static int total(Boolean promotedFilter, int pendingCount, int promotedCount) {
        if (promotedFilter == null) {
            return pendingCount + promotedCount;
        }
        return promotedFilter ? promotedCount : pendingCount;
    }

    /** The golden case after the highest one in use, and never below the base of the dataset. */
    public static String suggestedNextCaseId(int baseGoldenCaseNumber, int maxPromotedCaseNumber) {
        return String.format(Locale.ROOT, "G%03d", Math.max(baseGoldenCaseNumber, maxPromotedCaseNumber) + 1);
    }
}

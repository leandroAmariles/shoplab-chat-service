package com.shoplab.chat.domain.model;

import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.QueryIntent;

/**
 * Output produced by an intent classifier, consumed by {@code IntentFilterMapper} and traces (specs/LAB-36).
 */
public record IntentClassification(
        QueryIntent intent,
        double confidence,
        String classifierId,
        IntentFallbackReason fallbackReason,
        IntentFilterHints hints) {

    public IntentClassification {
        intent = intent == null ? QueryIntent.POLICY : intent;
        fallbackReason = fallbackReason == null ? IntentFallbackReason.NONE : fallbackReason;
        hints = hints == null ? IntentFilterHints.empty() : hints;
        classifierId = classifierId == null || classifierId.isBlank() ? "unknown" : classifierId;
    }

    public boolean isFallback() {
        return fallbackReason != IntentFallbackReason.NONE;
    }
}

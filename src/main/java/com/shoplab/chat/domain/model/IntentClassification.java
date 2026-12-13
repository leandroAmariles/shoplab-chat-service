package com.shoplab.chat.domain.model;

import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.ModelIntentClass;
import com.shoplab.chat.domain.model.enums.QueryIntent;

/**
 * Output produced by an intent classifier, consumed by {@code IntentFilterMapper} and traces (specs/LAB-36). The
 * optional fields of LAB-121 are only set by the model classifier: the version that answered, the class it predicted
 * (also when it is not used), the intent of the question before it and the tokens of the LLM variant.
 */
public record IntentClassification(
        QueryIntent intent,
        double confidence,
        String classifierId,
        IntentFallbackReason fallbackReason,
        IntentFilterHints hints,
        String modelVersion,
        ModelIntentClass predictedClass,
        QueryIntent previousIntent,
        TokenUsage usage) {

    public IntentClassification {
        intent = intent == null ? QueryIntent.POLICY : intent;
        fallbackReason = fallbackReason == null ? IntentFallbackReason.NONE : fallbackReason;
        hints = hints == null ? IntentFilterHints.empty() : hints;
        classifierId = classifierId == null || classifierId.isBlank() ? "unknown" : classifierId;
    }

    public IntentClassification(QueryIntent intent, double confidence, String classifierId,
            IntentFallbackReason fallbackReason, IntentFilterHints hints) {
        this(intent, confidence, classifierId, fallbackReason, hints, null, null, null, null);
    }

    public boolean isFallback() {
        return fallbackReason != IntentFallbackReason.NONE;
    }

    /** The same classification with the intent of the question before it. */
    public IntentClassification withPreviousIntent(QueryIntent previous) {
        return new IntentClassification(intent, confidence, classifierId, fallbackReason, hints, modelVersion,
                predictedClass, previous, usage);
    }

    /** The same classification as a fallback for {@code reason}: no intent, no hints, what was predicted is kept. */
    public IntentClassification asFallback(IntentFallbackReason reason) {
        return new IntentClassification(QueryIntent.POLICY, confidence, classifierId, reason,
                IntentFilterHints.empty(), modelVersion, predictedClass, previousIntent, usage);
    }
}

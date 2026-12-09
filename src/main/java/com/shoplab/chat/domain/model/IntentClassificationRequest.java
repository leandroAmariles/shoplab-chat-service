package com.shoplab.chat.domain.model;

import com.shoplab.chat.domain.model.enums.QueryIntent;

/**
 * Input passed to {@code IntentClassifierPort} without exposing infrastructure or PII details (specs/LAB-36).
 * {@code previousQuestion} is the last real question of the conversation (LAB-121): a classifier that can judge it in
 * the same call does so and returns its intent, which spares a second call per turn.
 */
public record IntentClassificationRequest(
        String message,
        QueryIntent previousIntent,
        boolean shortFollowUp,
        String previousQuestion) {

    public IntentClassificationRequest(String message, QueryIntent previousIntent, boolean shortFollowUp) {
        this(message, previousIntent, shortFollowUp, null);
    }
}

package com.shoplab.chat.domain.model;

import com.shoplab.chat.domain.model.enums.QueryIntent;

/**
 * Input passed to {@code IntentClassifierPort} without exposing infrastructure or PII details (specs/LAB-36).
 */
public record IntentClassificationRequest(
        String message,
        QueryIntent previousIntent,
        boolean shortFollowUp) {
}

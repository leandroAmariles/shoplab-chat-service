package com.shoplab.chat.domain.model;

import java.util.List;

/**
 * Input passed to {@code QueryRewriterPort} to disambiguate a follow-up question and/or expand search variants.
 *
 * @param message            current customer message (never altered for final answer generation)
 * @param recentTurns        recent conversation turns, oldest first
 * @param rewriteWithHistory whether history-aware disambiguation is requested
 * @param expandMultiQuery   whether alternative search variants are requested
 * @param maxVariants        maximum number of alternative variants requested from the model
 */
public record QueryRewriteRequest(
        String message,
        List<ConversationTurn> recentTurns,
        boolean rewriteWithHistory,
        boolean expandMultiQuery,
        int maxVariants) {

    public QueryRewriteRequest {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("message must not be blank");
        }
        recentTurns = recentTurns == null ? List.of() : List.copyOf(recentTurns);
        if (maxVariants < 0) {
            throw new IllegalArgumentException("maxVariants must not be negative");
        }
    }
}

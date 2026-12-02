package com.shoplab.chat.domain.model;

import com.shoplab.chat.domain.model.enums.QueryRewriteFallbackReason;
import java.util.List;
import java.util.Optional;

/**
 * Prepared search plan for a single chat turn (specs/LAB-37).
 *
 * @param originalMessage original customer message (kept intact for answer generation)
 * @param standaloneQuery disambiguated base query (element 0 of {@code queries})
 * @param queries         ordered, normalized, deduplicated queries to execute (1..maxQueries)
 * @param rewritten       true when LLM rewriting changed the base query
 * @param multiQueryUsed  true when more than one query is executed
 * @param fallbackReason  present when LLM rewrite/expansion fell back to deterministic query
 */
public record RewrittenQueryPlan(
        String originalMessage,
        String standaloneQuery,
        List<String> queries,
        boolean rewritten,
        boolean multiQueryUsed,
        Optional<QueryRewriteFallbackReason> fallbackReason) {

    public RewrittenQueryPlan {
        if (originalMessage == null || originalMessage.isBlank()) {
            throw new IllegalArgumentException("originalMessage must not be blank");
        }
        if (standaloneQuery == null || standaloneQuery.isBlank()) {
            throw new IllegalArgumentException("standaloneQuery must not be blank");
        }
        if (queries == null || queries.isEmpty()) {
            throw new IllegalArgumentException("queries must not be empty");
        }
        queries = List.copyOf(queries);
        fallbackReason = fallbackReason == null ? Optional.empty() : fallbackReason;
    }

    public static RewrittenQueryPlan single(String originalMessage, String query,
            Optional<QueryRewriteFallbackReason> fallbackReason) {
        return new RewrittenQueryPlan(originalMessage, query, List.of(query), false, false, fallbackReason);
    }
}

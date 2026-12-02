package com.shoplab.chat.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * Settings for history-aware query rewriting and multi-query expansion under {@code shoplab.chat.query-rewrite}
 * (specs/LAB-37).
 *
 * @param rewriteEnabled    enables history-aware query rewriting independently
 * @param multiQueryEnabled enables multi-query variant expansion independently
 * @param maxQueries        maximum total queries executed per turn (1..5), including the base query
 * @param historyTurns      maximum recent conversation turns included in the rewrite prompt window
 * @param timeout           maximum wait for the rewrite/expansion model call before deterministic fallback
 * @param rrfK              Reciprocal Rank Fusion smoothing constant {@code k} (> 0)
 * @param previewEnabled    enables the internal {@code /api/v1/chat/retrieval-preview} endpoint for evaluation
 */
@ConfigurationProperties("shoplab.chat.query-rewrite")
public record QueryRewriteProperties(
        Boolean rewriteEnabled,
        Boolean multiQueryEnabled,
        Integer maxQueries,
        Integer historyTurns,
        Duration timeout,
        Integer rrfK,
        Boolean previewEnabled) {

    public static final int MAX_ALLOWED_QUERIES = 5;
    private static final int DEFAULT_MAX_QUERIES = 3;
    private static final int DEFAULT_HISTORY_TURNS = 4;
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(2);
    private static final int DEFAULT_RRF_K = 60;

    @ConstructorBinding
    public QueryRewriteProperties {
        rewriteEnabled = rewriteEnabled == null ? Boolean.FALSE : rewriteEnabled;
        multiQueryEnabled = multiQueryEnabled == null ? Boolean.FALSE : multiQueryEnabled;
        maxQueries = maxQueries == null ? DEFAULT_MAX_QUERIES : maxQueries;
        historyTurns = historyTurns == null ? DEFAULT_HISTORY_TURNS : historyTurns;
        timeout = timeout == null ? DEFAULT_TIMEOUT : timeout;
        rrfK = rrfK == null ? DEFAULT_RRF_K : rrfK;
        previewEnabled = previewEnabled == null ? Boolean.FALSE : previewEnabled;
        if (maxQueries < 1 || maxQueries > MAX_ALLOWED_QUERIES) {
            throw new IllegalArgumentException(
                    "shoplab.chat.query-rewrite.max-queries must be between 1 and " + MAX_ALLOWED_QUERIES
                            + " but was " + maxQueries);
        }
        if (historyTurns < 0) {
            throw new IllegalArgumentException(
                    "shoplab.chat.query-rewrite.history-turns must not be negative but was " + historyTurns);
        }
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException(
                    "shoplab.chat.query-rewrite.timeout must be positive but was " + timeout);
        }
        if (rrfK <= 0) {
            throw new IllegalArgumentException(
                    "shoplab.chat.query-rewrite.rrf-k must be positive but was " + rrfK);
        }
    }

    public static QueryRewriteProperties disabled() {
        return new QueryRewriteProperties(false, false, 1, 0, DEFAULT_TIMEOUT, DEFAULT_RRF_K, false);
    }

    public static QueryRewriteProperties defaults() {
        return new QueryRewriteProperties(null, null, null, null, null, null, null);
    }
}

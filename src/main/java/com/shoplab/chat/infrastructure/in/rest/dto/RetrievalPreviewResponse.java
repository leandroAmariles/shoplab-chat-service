package com.shoplab.chat.infrastructure.in.rest.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * Response from internal/eval retrieval preview (specs/LAB-37, US3; specs/LAB-38).
 *
 * @param reranked             the hits are in the order the reranker gave
 * @param rerankMillis         time of the reranking step, {@code null} when the request did not ask for it
 * @param rerankFallbackReason why the order of the search was kept, {@code null} when it was not
 * @param candidates           candidates sent to the reranker, 0 when the request did not ask for it
 * @param intent               how the requested classifier routed the search, {@code null} when none was requested
 */
public record RetrievalPreviewResponse(
        String standaloneQuery,
        List<String> queries,
        boolean rewritten,
        String fallbackReason,
        List<HitDto> hits,
        boolean reranked,
        Long rerankMillis,
        String rerankFallbackReason,
        int candidates,
        @JsonInclude(JsonInclude.Include.NON_NULL) IntentDto intent) {

    public RetrievalPreviewResponse(String standaloneQuery, List<String> queries, boolean rewritten,
            String fallbackReason, List<HitDto> hits, boolean reranked, Long rerankMillis,
            String rerankFallbackReason, int candidates) {
        this(standaloneQuery, queries, rewritten, fallbackReason, hits, reranked, rerankMillis,
                rerankFallbackReason, candidates, null);
    }

    public RetrievalPreviewResponse(String standaloneQuery, List<String> queries, boolean rewritten,
            String fallbackReason, List<HitDto> hits) {
        this(standaloneQuery, queries, rewritten, fallbackReason, hits, false, null, null, 0, null);
    }

    /**
     * The routing of the search by the requested classifier (specs/LAB-121). No text of the question or the fragments.
     *
     * @param classifier    the classifier that answered ({@code none} when no classifier was asked for)
     * @param predictedClass the class of the model, {@code null} for the other variants
     * @param intent        the intent of the classification, {@code null} without a classifier
     * @param fallback      {@code none}, {@code low_confidence}, {@code timeout}, {@code error},
     *                      {@code unmapped_class} or {@code disabled}
     * @param filtered      the search used the filter of an intent
     * @param relaxed       the first search was empty and the filter was relaxed once
     * @param tokensIn      tokens of the question, only for the {@code llm} variant
     */
    public record IntentDto(
            String classifier,
            String predictedClass,
            String intent,
            Double confidence,
            String modelVersion,
            String fallback,
            boolean filtered,
            boolean relaxed,
            long classifyMillis,
            Integer tokensIn,
            Integer tokensOut) {
    }

    public record HitDto(
            String source,
            String title,
            String section,
            int position,
            double score) {
    }
}

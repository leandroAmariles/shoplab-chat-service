package com.shoplab.chat.infrastructure.in.rest.dto;

import java.util.List;

/**
 * Response from internal/eval retrieval preview (specs/LAB-37, US3; specs/LAB-38).
 *
 * @param reranked             the hits are in the order the reranker gave
 * @param rerankMillis         time of the reranking step, {@code null} when the request did not ask for it
 * @param rerankFallbackReason why the order of the search was kept, {@code null} when it was not
 * @param candidates           candidates sent to the reranker, 0 when the request did not ask for it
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
        int candidates) {

    public RetrievalPreviewResponse(String standaloneQuery, List<String> queries, boolean rewritten,
            String fallbackReason, List<HitDto> hits) {
        this(standaloneQuery, queries, rewritten, fallbackReason, hits, false, null, null, 0);
    }

    public record HitDto(
            String source,
            String title,
            String section,
            int position,
            double score) {
    }
}

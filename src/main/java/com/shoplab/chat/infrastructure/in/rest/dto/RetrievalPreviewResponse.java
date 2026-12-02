package com.shoplab.chat.infrastructure.in.rest.dto;

import java.util.List;

/**
 * Response from internal/eval retrieval preview (specs/LAB-37, US3).
 */
public record RetrievalPreviewResponse(
        String standaloneQuery,
        List<String> queries,
        boolean rewritten,
        String fallbackReason,
        List<HitDto> hits) {

    public record HitDto(
            String source,
            String title,
            String section,
            int position,
            double score) {
    }
}

package com.shoplab.chat.infrastructure.in.rest.dto;

import com.shoplab.chat.domain.model.enums.SearchMode;
import java.util.List;

/**
 * Request for internal/eval retrieval preview (specs/LAB-37, US3; specs/LAB-38).
 *
 * @param rerank when {@code true}, retrieves the whole candidate pool and returns the best {@code limit} reordered by
 *               the cross-encoder, whatever {@code shoplab.chat.rerank.enabled} says; absent or {@code false} is the
 *               preview of before LAB-38
 */
public record RetrievalPreviewRequest(
        String question,
        List<TurnDto> history,
        Integer limit,
        SearchMode searchMode,
        Boolean rerank) {

    public RetrievalPreviewRequest(String question, List<TurnDto> history, Integer limit, SearchMode searchMode) {
        this(question, history, limit, searchMode, null);
    }

    public record TurnDto(String question, String answer) {
    }
}

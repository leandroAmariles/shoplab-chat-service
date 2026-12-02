package com.shoplab.chat.infrastructure.in.rest.dto;

import com.shoplab.chat.domain.model.enums.SearchMode;
import java.util.List;

/**
 * Request for internal/eval retrieval preview (specs/LAB-37, US3).
 */
public record RetrievalPreviewRequest(
        String question,
        List<TurnDto> history,
        Integer limit,
        SearchMode searchMode) {

    public record TurnDto(String question, String answer) {
    }
}

package com.shoplab.chat.domain.model;

import java.math.BigDecimal;
import java.util.List;

/**
 * Optional structured metadata filter hints deterministically extracted from a customer message (specs/LAB-36).
 */
public record IntentFilterHints(
        List<String> topics,
        String documentType,
        String category,
        BigDecimal minPrice,
        BigDecimal maxPrice,
        Boolean inStock) {

    public IntentFilterHints {
        topics = topics == null ? List.of() : List.copyOf(topics);
    }

    public static IntentFilterHints empty() {
        return new IntentFilterHints(List.of(), null, null, null, null, null);
    }

    public boolean hasExplicitProductConstraints() {
        return minPrice != null || maxPrice != null || inStock != null;
    }
}

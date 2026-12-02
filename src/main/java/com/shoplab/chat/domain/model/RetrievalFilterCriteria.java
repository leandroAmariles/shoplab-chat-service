package com.shoplab.chat.domain.model;

import java.math.BigDecimal;
import java.util.List;

/**
 * Metadata filter criteria forwarded to {@code retrieval-service} through {@code KnowledgeContextPort} (specs/LAB-36).
 */
public record RetrievalFilterCriteria(
        String sourceType,
        List<String> topics,
        String documentType,
        String category,
        BigDecimal minPrice,
        BigDecimal maxPrice,
        Boolean inStock) {

    public static final String SOURCE_KNOWLEDGE = "KNOWLEDGE";
    public static final String SOURCE_PRODUCT = "PRODUCT";

    public RetrievalFilterCriteria {
        sourceType = sourceType == null || sourceType.isBlank() ? SOURCE_KNOWLEDGE : sourceType;
        topics = topics == null ? List.of() : List.copyOf(topics);
    }

    public static RetrievalFilterCriteria defaultKnowledge() {
        return new RetrievalFilterCriteria(SOURCE_KNOWLEDGE, List.of(), null, null, null, null, null);
    }

    public static RetrievalFilterCriteria defaultProduct() {
        return new RetrievalFilterCriteria(SOURCE_PRODUCT, List.of(), null, null, null, null, null);
    }

    public boolean isDefaultKnowledge() {
        return SOURCE_KNOWLEDGE.equals(sourceType) && !hasSecondaryFilters();
    }

    public boolean hasSecondaryFilters() {
        return !topics.isEmpty()
                || documentType != null
                || category != null
                || minPrice != null
                || maxPrice != null
                || inStock != null;
    }

    public RetrievalFilterCriteria withoutSecondaryFilters() {
        return new RetrievalFilterCriteria(sourceType, List.of(), null, null, null, null, null);
    }
}

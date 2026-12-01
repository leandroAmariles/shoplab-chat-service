package com.shoplab.chat.domain.model.enums;

import java.util.Locale;

/** Closed taxonomy of retrieval intents for customer queries (specs/LAB-36). */
public enum QueryIntent {
    POLICY,
    PRODUCT,
    ORDER;

    public String tagValue() {
        return name().toLowerCase(Locale.ROOT);
    }
}

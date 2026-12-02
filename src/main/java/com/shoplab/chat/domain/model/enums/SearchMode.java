package com.shoplab.chat.domain.model.enums;

import java.util.Locale;

/** How the knowledge search retrieves fragments: by vector similarity only or fusing it with full-text search. */
public enum SearchMode {
    VECTOR,
    HYBRID;

    /** The value of the {@code searchMode} query parameter of the retrieval service. */
    public String externalValue() {
        return name();
    }

    /** The value the quality reports use for the mode (lower case). */
    public String reportValue() {
        return name().toLowerCase(Locale.ROOT);
    }
}

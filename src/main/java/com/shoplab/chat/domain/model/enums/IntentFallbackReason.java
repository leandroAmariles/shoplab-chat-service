package com.shoplab.chat.domain.model.enums;

import java.util.Locale;

/** Reason why intent classification fell back to the default KNOWLEDGE path (specs/LAB-36). */
public enum IntentFallbackReason {
    NONE,
    LOW_CONFIDENCE,
    ERROR,
    TIMEOUT,
    DISABLED,
    /** The model predicted a class that has no retrieval filter ({@code escalado}, {@code charla}; LAB-121). */
    UNMAPPED_CLASS;

    public String tagValue() {
        return name().toLowerCase(Locale.ROOT);
    }
}

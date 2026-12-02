package com.shoplab.chat.domain.model.enums;

/**
 * Why the LLM query rewrite/expansion step fell back to the deterministic query (specs/LAB-37, FR-008).
 */
public enum QueryRewriteFallbackReason {
    TIMEOUT,
    MODEL_ERROR,
    INVALID_OUTPUT
}

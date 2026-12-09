package com.shoplab.chat.domain.model.enums;

/** Why a turn kept the order of the search instead of the one the reranker gave (specs/LAB-38). */
public enum RerankFallbackReason {

    /** The reranker did not answer within the configured time. */
    TIMEOUT,

    /** The call failed: connection refused, an HTTP error status, a body that could not be read. */
    UNAVAILABLE,

    /** It answered, but not with a usable ranking: unknown, repeated or missing candidates, or a bad score. */
    INVALID_RESPONSE
}

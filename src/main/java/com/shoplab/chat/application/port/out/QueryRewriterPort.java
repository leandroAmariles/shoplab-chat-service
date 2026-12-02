package com.shoplab.chat.application.port.out;

import com.shoplab.chat.domain.model.QueryRewriteRequest;
import com.shoplab.chat.domain.model.RewrittenQueryResult;
import reactor.core.publisher.Mono;

/**
 * Outbound port for history-aware query disambiguation and multi-query variant generation (specs/LAB-37).
 * Implementations MUST be non-blocking.
 */
public interface QueryRewriterPort {

    Mono<RewrittenQueryResult> rewrite(QueryRewriteRequest request);
}

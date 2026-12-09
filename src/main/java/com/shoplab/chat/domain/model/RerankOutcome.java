package com.shoplab.chat.domain.model;

import com.shoplab.chat.domain.model.enums.RerankFallbackReason;
import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * What the reranking step of a turn did (specs/LAB-38). It is what the metrics and the trace report: counts, the reason
 * and the time, never a text.
 *
 * @param fragments      the fragments to hand on, at most {@code finalTopK}: reranked, or in the order of the search
 *                       when the step fell back
 * @param fallbackReason why the order of the search was kept; {@code null} when the reranker's order was used
 * @param sent           candidates that were sent to the reranker
 * @param elapsed        time the step took, including the wait of a call that timed out
 */
public record RerankOutcome(List<ContextFragment> fragments, @Nullable RerankFallbackReason fallbackReason, int sent,
        Duration elapsed) {

    public RerankOutcome {
        fragments = List.copyOf(fragments);
    }

    /** Whether the order of the fragments is the reranker's. */
    public boolean reranked() {
        return fallbackReason == null;
    }
}

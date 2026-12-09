package com.shoplab.chat.application.port.out;

import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RerankedCandidate;
import java.util.List;
import reactor.core.publisher.Mono;

/** The cross-encoder that reorders the candidates of a search (specs/LAB-38). */
public interface RerankerPort {

    /**
     * The best {@code topN} candidates for the question, best first, each pointing at its position in
     * {@code candidates}. Any failure is the error of the {@code Mono}; deciding what a failure means for the turn is
     * the caller's.
     */
    Mono<List<RerankedCandidate>> rerank(String question, List<ContextFragment> candidates, int topN);
}

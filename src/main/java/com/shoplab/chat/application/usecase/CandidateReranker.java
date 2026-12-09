package com.shoplab.chat.application.usecase;

import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.application.port.out.RerankerPort;
import com.shoplab.chat.config.RerankProperties;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RerankOutcome;
import com.shoplab.chat.domain.model.RerankedCandidate;
import com.shoplab.chat.domain.model.enums.RerankFallbackReason;
import java.io.Serial;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * The policy of the reranking step (specs/LAB-38): the best {@code finalTopK} of the candidates, in the order the
 * reranker gives, and the order of the search when it cannot be had. It never fails and never retries: a slow or absent
 * reranker costs a turn at most the configured timeout and no answer.
 */
@Service
public class CandidateReranker {

    private static final Logger LOG = LoggerFactory.getLogger(CandidateReranker.class);

    private final RerankerPort reranker;
    private final RerankProperties properties;
    private final ChatMetricsPort metrics;

    public CandidateReranker(RerankerPort reranker, RerankProperties properties, ChatMetricsPort metrics) {
        this.reranker = reranker;
        this.properties = properties;
        this.metrics = metrics;
    }

    /**
     * @param question   what the customer asked, not the rewritten search queries
     * @param candidates fragments that passed the similarity threshold, in the order of the search
     */
    public Mono<RerankOutcome> rerank(String question, List<ContextFragment> candidates) {
        return rerank(question, candidates, properties.finalTopK());
    }

    /** The same with another number of fragments to keep, which is what the evaluation preview asks for. */
    public Mono<RerankOutcome> rerank(String question, List<ContextFragment> candidates, int keep) {
        if (candidates.isEmpty()) {
            return Mono.just(new RerankOutcome(List.of(), null, 0, Duration.ZERO));
        }
        int topN = Math.min(keep, candidates.size());
        long startedAt = System.nanoTime();
        return Mono.defer(() -> reranker.rerank(question, candidates, topN))
                .timeout(properties.timeout())
                .map(ranking -> validated(ranking, candidates.size(), topN))
                .map(ranking -> new RerankOutcome(pick(ranking, candidates), null, candidates.size(),
                        since(startedAt)))
                .onErrorResume(error -> Mono.just(fallback(error, candidates, topN, since(startedAt))))
                .doOnNext(outcome -> metrics.recordRerank(outcome.elapsed(), outcome.fallbackReason(),
                        outcome.sent(), outcome.fragments().size()));
    }

    /** A ranking is usable when it points at existing, different candidates, no more than were asked for. */
    private static List<RerankedCandidate> validated(List<RerankedCandidate> ranking, int candidates, int topN) {
        Set<Integer> seen = new HashSet<>();
        boolean usable = !ranking.isEmpty() && ranking.size() <= topN;
        for (RerankedCandidate candidate : ranking) {
            usable = usable && candidate.index() < candidates && seen.add(candidate.index());
        }
        if (!usable) {
            throw new InvalidRankingException();
        }
        return ranking;
    }

    private static List<ContextFragment> pick(List<RerankedCandidate> ranking, List<ContextFragment> candidates) {
        List<ContextFragment> picked = new ArrayList<>(ranking.size());
        for (RerankedCandidate candidate : ranking) {
            picked.add(candidates.get(candidate.index()));
        }
        return picked;
    }

    private RerankOutcome fallback(Throwable error, List<ContextFragment> candidates, int topN, Duration elapsed) {
        RerankFallbackReason reason = classify(error);
        // Counts and the reason only: the question and the fragments are never logged.
        LOG.warn("Reranking skipped, the order of the search is kept: reason={}, candidates={}, kept={}", reason,
                candidates.size(), topN);
        return new RerankOutcome(candidates.subList(0, topN), reason, candidates.size(), elapsed);
    }

    private static RerankFallbackReason classify(Throwable error) {
        if (error instanceof TimeoutException) {
            return RerankFallbackReason.TIMEOUT;
        }
        if (error instanceof InvalidRankingException || error instanceof IllegalArgumentException) {
            return RerankFallbackReason.INVALID_RESPONSE;
        }
        return RerankFallbackReason.UNAVAILABLE;
    }

    private static Duration since(long startedAt) {
        return Duration.ofNanos(System.nanoTime() - startedAt);
    }

    /** The reranker answered with a ranking that cannot be used. */
    private static final class InvalidRankingException extends RuntimeException {

        @Serial
        private static final long serialVersionUID = 1L;

        InvalidRankingException() {
            super("The reranker answered with an unusable ranking", null, false, false);
        }
    }
}

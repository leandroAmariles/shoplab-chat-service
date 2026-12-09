package com.shoplab.chat.infrastructure.in.rest;

import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.application.usecase.CandidateReranker;
import com.shoplab.chat.application.usecase.QueryPreparationService;
import com.shoplab.chat.config.QueryRewriteProperties;
import com.shoplab.chat.config.RagProperties;
import com.shoplab.chat.config.RerankProperties;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.RerankOutcome;
import com.shoplab.chat.domain.model.RetrievedContext;
import com.shoplab.chat.domain.model.RewrittenQueryPlan;
import com.shoplab.chat.domain.model.enums.SearchMode;
import com.shoplab.chat.domain.service.QueryFusion;
import com.shoplab.chat.infrastructure.in.rest.dto.RetrievalPreviewRequest;
import com.shoplab.chat.infrastructure.in.rest.dto.RetrievalPreviewResponse;
import com.shoplab.chat.infrastructure.in.rest.dto.RetrievalPreviewResponse.HitDto;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Internal evaluation endpoint that runs query rewriting, multi-query expansion, and RRF fusion without streaming
 * an LLM answer so {@code shoplab-eval} can measure before/after {@code recall@k} (specs/LAB-37, US3). With
 * {@code rerank=true} it also retrieves the whole candidate pool and reorders it with the cross-encoder, which is what
 * the comparison of LAB-38 measures; neither side applies the similarity threshold, so both are the ranking alone.
 */
@RestController
@RequestMapping("/api/v1/chat")
@ConditionalOnProperty(name = "shoplab.chat.query-rewrite.preview-enabled", havingValue = "true")
public class RetrievalPreviewController {

    private final QueryPreparationService queryPreparation;
    private final KnowledgeContextPort knowledgeContext;
    private final QueryRewriteProperties rewriteProperties;
    private final RagProperties ragProperties;
    private final CandidateReranker candidateReranker;
    private final RerankProperties rerankProperties;

    public RetrievalPreviewController(
            QueryPreparationService queryPreparation,
            KnowledgeContextPort knowledgeContext,
            QueryRewriteProperties rewriteProperties,
            RagProperties ragProperties,
            CandidateReranker candidateReranker,
            RerankProperties rerankProperties) {
        this.queryPreparation = queryPreparation;
        this.knowledgeContext = knowledgeContext;
        this.rewriteProperties = rewriteProperties;
        this.ragProperties = ragProperties;
        this.candidateReranker = candidateReranker;
        this.rerankProperties = rerankProperties;
    }

    @PostMapping("/retrieval-preview")
    public Mono<RetrievalPreviewResponse> preview(@RequestBody RetrievalPreviewRequest request) {
        List<ConversationTurn> turns = request.history() == null ? List.of()
                : request.history().stream()
                        .map(t -> new ConversationTurn(t.question(), t.answer()))
                        .toList();
        boolean rerank = Boolean.TRUE.equals(request.rerank());
        int defaultLimit = rerank ? rerankProperties.finalTopK() : ragProperties.topK();
        int limit = request.limit() == null || request.limit() <= 0 ? defaultLimit : request.limit();
        // The pool the reranker chooses from is wider than what is kept; without it the search asks for what is kept.
        int depth = rerank ? Math.max(limit, rerankProperties.candidatePoolSize()) : limit;
        SearchMode mode = request.searchMode() == null ? ragProperties.searchMode() : request.searchMode();

        return queryPreparation.prepare(request.question(), turns)
                .flatMap(plan -> Flux.fromIterable(plan.queries())
                        .flatMap(q -> knowledgeContext.retrieveContext(q, depth, null, mode)
                                .map(RetrievedContext::fragments)
                                .onErrorResume(err -> Mono.just(List.of())))
                        .collectList()
                        .map(lists -> QueryFusion.fuse(lists, rewriteProperties.rrfK(), depth).fragments())
                        .flatMap(fused -> rerank
                                ? candidateReranker.rerank(request.question(), fused, limit)
                                : Mono.just(new RerankOutcome(fused, null, 0, Duration.ZERO)))
                        .map(outcome -> respond(plan, outcome, rerank)));
    }

    private static RetrievalPreviewResponse respond(RewrittenQueryPlan plan, RerankOutcome outcome, boolean rerank) {
        List<HitDto> hits = outcome.fragments().stream()
                .map(f -> new HitDto(f.source(), f.title(), f.section(), f.position(), f.score()))
                .toList();
        return new RetrievalPreviewResponse(
                plan.standaloneQuery(),
                plan.queries(),
                plan.rewritten(),
                plan.fallbackReason() == null ? null : plan.fallbackReason().name(),
                hits,
                rerank && outcome.reranked() && outcome.sent() > 0,
                rerank ? outcome.elapsed().toMillis() : null,
                outcome.fallbackReason() == null ? null : outcome.fallbackReason().name(),
                outcome.sent());
    }
}

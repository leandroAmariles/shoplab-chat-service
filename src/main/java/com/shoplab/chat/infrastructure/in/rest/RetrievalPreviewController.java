package com.shoplab.chat.infrastructure.in.rest;

import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.application.usecase.CandidateReranker;
import com.shoplab.chat.application.usecase.IntentPreviewRouter;
import com.shoplab.chat.application.usecase.IntentPreviewRouter.PreviewRoute;
import com.shoplab.chat.application.usecase.IntentPreviewRouter.Variant;
import com.shoplab.chat.application.usecase.QueryPreparationService;
import com.shoplab.chat.config.QueryRewriteProperties;
import com.shoplab.chat.config.RagProperties;
import com.shoplab.chat.config.RerankProperties;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.domain.model.TokenUsage;
import com.shoplab.chat.domain.model.RerankOutcome;
import com.shoplab.chat.domain.model.RetrievedContext;
import com.shoplab.chat.domain.model.RewrittenQueryPlan;
import com.shoplab.chat.domain.model.enums.SearchMode;
import com.shoplab.chat.domain.service.QueryFusion;
import com.shoplab.chat.infrastructure.in.rest.dto.RetrievalPreviewRequest;
import com.shoplab.chat.infrastructure.in.rest.dto.RetrievalPreviewResponse;
import com.shoplab.chat.infrastructure.in.rest.dto.RetrievalPreviewResponse.HitDto;
import com.shoplab.chat.infrastructure.in.rest.dto.RetrievalPreviewResponse.IntentDto;
import com.shoplab.chat.shared.exception.ExceptionUtil;
import com.shoplab.chat.shared.exception.ResponseCodeEnum;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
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
 * With {@code classifier} it routes the search as a turn would by the intent of the chosen variant, which is what the
 * comparison of LAB-121 measures.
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
    private final IntentPreviewRouter intentRouter;

    public RetrievalPreviewController(
            QueryPreparationService queryPreparation,
            KnowledgeContextPort knowledgeContext,
            QueryRewriteProperties rewriteProperties,
            RagProperties ragProperties,
            CandidateReranker candidateReranker,
            RerankProperties rerankProperties,
            IntentPreviewRouter intentRouter) {
        this.queryPreparation = queryPreparation;
        this.knowledgeContext = knowledgeContext;
        this.rewriteProperties = rewriteProperties;
        this.ragProperties = ragProperties;
        this.candidateReranker = candidateReranker;
        this.rerankProperties = rerankProperties;
        this.intentRouter = intentRouter;
    }

    @PostMapping("/retrieval-preview")
    public Mono<RetrievalPreviewResponse> preview(@RequestBody RetrievalPreviewRequest request) {
        Optional<Variant> variant = variantOf(request.classifier());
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
        String previousQuestion = turns.isEmpty() ? null : turns.get(turns.size() - 1).question();

        Mono<Optional<PreviewRoute>> routed = variant.isEmpty() ? Mono.just(Optional.empty())
                : intentRouter.route(variant.get(), request.question(), previousQuestion).map(Optional::of);
        return routed.flatMap(route -> queryPreparation.prepare(request.question(), turns)
                .flatMap(plan -> search(plan, depth, mode, route.map(r -> r.plan().initialFilter()).orElse(null))
                        .flatMap(first -> relaxIfEmpty(first, plan, depth, mode, route))
                        .flatMap(searched -> (rerank
                                ? candidateReranker.rerank(request.question(), searched.fragments(), limit)
                                : Mono.just(new RerankOutcome(searched.fragments(), null, 0, Duration.ZERO)))
                                .map(outcome -> respond(plan, outcome, rerank,
                                        route.map(r -> intentOf(r, searched.relaxed())).orElse(null))))));
    }

    /** The searches of every query of the plan, fused: what a turn does for one filter. */
    private Mono<List<ContextFragment>> search(RewrittenQueryPlan plan, int depth, SearchMode mode,
            RetrievalFilterCriteria filter) {
        return Flux.fromIterable(plan.queries())
                .flatMap(q -> knowledgeContext.retrieveContext(q, depth, filter, mode)
                        .map(RetrievedContext::fragments)
                        .onErrorResume(err -> Mono.just(List.of())))
                .collectList()
                .map(lists -> QueryFusion.fuse(lists, rewriteProperties.rrfK(), depth).fragments());
    }

    /** As in a turn: an empty search with a relaxed filter in the plan is repeated once with it, never more. */
    private Mono<Searched> relaxIfEmpty(List<ContextFragment> first, RewrittenQueryPlan plan, int depth,
            SearchMode mode, Optional<PreviewRoute> route) {
        RetrievalFilterCriteria relaxed = route.map(r -> r.plan().relaxedFilter()).orElse(null);
        if (!first.isEmpty() || relaxed == null) {
            return Mono.just(new Searched(first, false));
        }
        return search(plan, depth, mode, relaxed).map(fragments -> new Searched(fragments, true));
    }

    private static Optional<Variant> variantOf(String classifier) {
        if (classifier == null) {
            return Optional.empty();
        }
        return Optional.of(Variant.parse(classifier)
                .orElseThrow(() -> ExceptionUtil.business(ResponseCodeEnum.INVALID_PREVIEW_CLASSIFIER)));
    }

    private static IntentDto intentOf(PreviewRoute route, boolean relaxed) {
        IntentClassification classification = route.plan().effectiveClassification();
        boolean none = route.variant() == Variant.NONE;
        TokenUsage tokens = route.tokens();
        return new IntentDto(
                none ? "none" : classification.classifierId(),
                classification.predictedClass() == null ? null : classification.predictedClass().externalValue(),
                none || classification.isFallback() ? null
                        : classification.intent().name().toLowerCase(Locale.ROOT),
                none ? null : classification.confidence(),
                classification.modelVersion(),
                classification.fallbackReason().name().toLowerCase(Locale.ROOT),
                !classification.isFallback(),
                relaxed,
                route.classifyMillis(),
                tokens == null ? null : tokens.inputTokens(),
                tokens == null ? null : tokens.outputTokens());
    }

    private record Searched(List<ContextFragment> fragments, boolean relaxed) {
    }

    private static RetrievalPreviewResponse respond(RewrittenQueryPlan plan, RerankOutcome outcome, boolean rerank,
            IntentDto intent) {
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
                outcome.sent(),
                intent);
    }
}

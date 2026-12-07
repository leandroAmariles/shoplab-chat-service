package com.shoplab.chat.infrastructure.in.rest;

import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.application.usecase.QueryPreparationService;
import com.shoplab.chat.config.QueryRewriteProperties;
import com.shoplab.chat.config.RagProperties;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.RetrievedContext;
import com.shoplab.chat.domain.model.enums.SearchMode;
import com.shoplab.chat.domain.service.QueryFusion;
import com.shoplab.chat.infrastructure.in.rest.dto.RetrievalPreviewRequest;
import com.shoplab.chat.infrastructure.in.rest.dto.RetrievalPreviewResponse;
import com.shoplab.chat.infrastructure.in.rest.dto.RetrievalPreviewResponse.HitDto;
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
 * an LLM answer so {@code shoplab-eval} can measure before/after {@code recall@k} (specs/LAB-37, US3).
 */
@RestController
@RequestMapping("/api/v1/chat")
@ConditionalOnProperty(name = "shoplab.chat.query-rewrite.preview-enabled", havingValue = "true")
public class RetrievalPreviewController {

    private final QueryPreparationService queryPreparation;
    private final KnowledgeContextPort knowledgeContext;
    private final QueryRewriteProperties rewriteProperties;
    private final RagProperties ragProperties;

    public RetrievalPreviewController(
            QueryPreparationService queryPreparation,
            KnowledgeContextPort knowledgeContext,
            QueryRewriteProperties rewriteProperties,
            RagProperties ragProperties) {
        this.queryPreparation = queryPreparation;
        this.knowledgeContext = knowledgeContext;
        this.rewriteProperties = rewriteProperties;
        this.ragProperties = ragProperties;
    }

    @PostMapping("/retrieval-preview")
    public Mono<RetrievalPreviewResponse> preview(@RequestBody RetrievalPreviewRequest request) {
        List<ConversationTurn> turns = request.history() == null ? List.of()
                : request.history().stream()
                        .map(t -> new ConversationTurn(t.question(), t.answer()))
                        .toList();
        int limit = request.limit() == null || request.limit() <= 0 ? ragProperties.topK() : request.limit();
        SearchMode mode = request.searchMode() == null ? ragProperties.searchMode() : request.searchMode();

        return queryPreparation.prepare(request.question(), turns)
                .flatMap(plan -> Flux.fromIterable(plan.queries())
                        .flatMap(q -> knowledgeContext.retrieveContext(q, limit, null, mode)
                                .map(RetrievedContext::fragments)
                                .onErrorResume(err -> Mono.just(List.of())))
                        .collectList()
                        .map(lists -> {
                            List<ContextFragment> fused = QueryFusion.fuse(
                                    lists, rewriteProperties.rrfK(), limit).fragments();
                            List<HitDto> hits = fused.stream()
                                    .map(f -> new HitDto(f.source(), f.title(), f.section(), f.position(), f.score()))
                                    .toList();
                            return new RetrievalPreviewResponse(
                                    plan.standaloneQuery(),
                                    plan.queries(),
                                    plan.rewritten(),
                                    plan.fallbackReason() == null ? null : plan.fallbackReason().name(),
                                    hits);
                        }));
    }
}

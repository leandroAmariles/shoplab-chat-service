package com.shoplab.chat.application.usecase;

import com.shoplab.chat.application.port.in.StreamChatServicePort;
import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.application.port.out.ChatModelPort;
import com.shoplab.chat.application.port.out.ChatTracePort;
import com.shoplab.chat.application.port.out.IntentClassifierException;
import com.shoplab.chat.application.port.out.IntentClassifierPort;
import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.application.port.out.TurnTrace;
import com.shoplab.chat.config.ChatProperties;
import com.shoplab.chat.config.IntentRoutingProperties;
import com.shoplab.chat.config.QueryRewriteProperties;
import com.shoplab.chat.config.RagProperties;
import com.shoplab.chat.config.RerankProperties;
import com.shoplab.chat.domain.service.QueryFusion;
import com.shoplab.chat.domain.model.RewrittenQueryPlan;
import com.shoplab.chat.domain.exception.ChatModelException;
import com.shoplab.chat.domain.model.AnswerSource;
import com.shoplab.chat.domain.model.ChatEvent;
import com.shoplab.chat.domain.model.ChatEvent.DoneEvent;
import com.shoplab.chat.domain.model.ChatEvent.ErrorEvent;
import com.shoplab.chat.domain.model.ChatEvent.SourcesEvent;
import com.shoplab.chat.domain.model.ChatEvent.TokenEvent;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.ConversationId;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.HistorySelection;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.RerankOutcome;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.domain.model.RetrievalTrace;
import com.shoplab.chat.domain.model.RetrievedContext;
import com.shoplab.chat.domain.model.StreamChatCommand;
import com.shoplab.chat.domain.model.enums.ChatOutcome;
import com.shoplab.chat.domain.model.enums.CitationOutcome;
import com.shoplab.chat.domain.model.enums.ContextOutcome;
import com.shoplab.chat.domain.model.constants.GatewayConstants;
import com.shoplab.chat.domain.model.constants.IntentRoutingConstants;
import com.shoplab.chat.domain.model.constants.PromptConstants;
import com.shoplab.chat.domain.model.enums.ClassifierProvider;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.NoContextMode;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import com.shoplab.chat.domain.model.enums.SearchMode;
import com.shoplab.chat.domain.model.enums.TurnKind;
import com.shoplab.chat.shared.constants.GatewayHeaders;
import com.shoplab.chat.shared.exception.ExceptionUtil;
import com.shoplab.chat.shared.exception.HelpdeskException;
import com.shoplab.chat.shared.exception.ResponseCodeEnum;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.util.context.Context;

@Service
public class StreamChatUseCase implements StreamChatServicePort {

    private static final Logger LOG = LoggerFactory.getLogger(StreamChatUseCase.class);

    private final ChatModelPort chatModel;
    private final KnowledgeContextPort knowledgeContext;
    private final ContextSelector contextSelector;
    private final ConversationHistory history;
    private final ChatMetricsPort metrics;
    private final ChatProperties properties;
    private final RagProperties ragProperties;
    private final ChatTracePort chatTrace;
    private final SmallTalk smallTalk;
    private final IntentClassifierPort intentClassifier;
    private final IntentFilterMapper intentMapper;
    private final IntentRoutingProperties routing;
    private final QueryPreparationService queryPreparation;
    private final QueryRewriteProperties queryRewriteProperties;
    private final CandidateReranker candidateReranker;
    private final RerankProperties rerankProperties;

    /** The chat without intent routing: every question is searched in the knowledge base as before LAB-36. */
    public StreamChatUseCase(ChatModelPort chatModel, KnowledgeContextPort knowledgeContext,
            ContextSelector contextSelector, ConversationHistory history, ChatMetricsPort metrics,
            ChatProperties properties, RagProperties ragProperties, ChatTracePort chatTrace, SmallTalk smallTalk) {
        this(chatModel, knowledgeContext, contextSelector, history, metrics, properties, ragProperties, chatTrace,
                smallTalk, null, null, IntentRoutingProperties.disabled(), null, QueryRewriteProperties.disabled(),
                null, RerankProperties.disabled());
    }

    public StreamChatUseCase(ChatModelPort chatModel, KnowledgeContextPort knowledgeContext,
            ContextSelector contextSelector, ConversationHistory history, ChatMetricsPort metrics,
            ChatProperties properties, RagProperties ragProperties, ChatTracePort chatTrace, SmallTalk smallTalk,
            IntentClassifierPort intentClassifier, IntentFilterMapper intentMapper,
            IntentRoutingProperties routing) {
        this(chatModel, knowledgeContext, contextSelector, history, metrics, properties, ragProperties, chatTrace,
                smallTalk, intentClassifier, intentMapper, routing, null, QueryRewriteProperties.disabled(), null,
                RerankProperties.disabled());
    }

    /** The chat before LAB-38: no reranking of the candidates. */
    public StreamChatUseCase(ChatModelPort chatModel, KnowledgeContextPort knowledgeContext,
            ContextSelector contextSelector, ConversationHistory history, ChatMetricsPort metrics,
            ChatProperties properties, RagProperties ragProperties, ChatTracePort chatTrace, SmallTalk smallTalk,
            IntentClassifierPort intentClassifier, IntentFilterMapper intentMapper,
            IntentRoutingProperties routing, QueryPreparationService queryPreparation,
            QueryRewriteProperties queryRewriteProperties) {
        this(chatModel, knowledgeContext, contextSelector, history, metrics, properties, ragProperties, chatTrace,
                smallTalk, intentClassifier, intentMapper, routing, queryPreparation, queryRewriteProperties, null,
                RerankProperties.disabled());
    }

    @Autowired
    public StreamChatUseCase(ChatModelPort chatModel, KnowledgeContextPort knowledgeContext,
            ContextSelector contextSelector, ConversationHistory history, ChatMetricsPort metrics,
            ChatProperties properties, RagProperties ragProperties, ChatTracePort chatTrace, SmallTalk smallTalk,
            IntentClassifierPort intentClassifier, IntentFilterMapper intentMapper,
            IntentRoutingProperties routing, QueryPreparationService queryPreparation,
            QueryRewriteProperties queryRewriteProperties, CandidateReranker candidateReranker,
            RerankProperties rerankProperties) {
        this.chatModel = chatModel;
        this.knowledgeContext = knowledgeContext;
        this.contextSelector = contextSelector;
        this.history = history;
        this.metrics = metrics;
        this.properties = properties;
        this.ragProperties = ragProperties;
        this.chatTrace = chatTrace;
        this.smallTalk = smallTalk;
        this.intentClassifier = intentClassifier;
        this.intentMapper = intentMapper;
        this.routing = routing;
        this.queryPreparation = queryPreparation;
        this.queryRewriteProperties = queryRewriteProperties == null
                ? QueryRewriteProperties.disabled() : queryRewriteProperties;
        this.candidateReranker = candidateReranker;
        this.rerankProperties = rerankProperties == null ? RerankProperties.disabled() : rerankProperties;
    }

    @Override
    public Flux<ChatEvent> stream(StreamChatCommand command) {
        return Flux.defer(() -> {
            validate(command);
            Optional<ConversationId> conversation = history.conversationOf(command);
            LOG.info("Chat request received: requestId={}, messageLength={}, conversation={}", command.requestId(),
                    command.message().length(), conversation.isPresent());
            long startedAt = System.nanoTime();
            AtomicInteger fragments = new AtomicInteger();
            AtomicBoolean firstTokenSeen = new AtomicBoolean();
            AtomicBoolean responseRecorded = new AtomicBoolean();
            AtomicBoolean fixedMessageAnswer = new AtomicBoolean();
            AtomicReference<List<String>> deliveredDocuments = new AtomicReference<>(List.of());
            StringBuilder answerText = new StringBuilder();
            return chatTrace.traceTurn(command, trace -> turn(command, conversation.orElse(null), trace, startedAt,
                    fragments, firstTokenSeen, fixedMessageAnswer, deliveredDocuments, answerText)
                    .concatWith(Mono.defer(() -> finish(command, conversation.orElse(null), answerText,
                            fragments, deliveredDocuments.get())))
                    .doOnComplete(() -> record(responseRecorded, ChatOutcome.COMPLETED, startedAt))
                    .doOnCancel(() -> record(responseRecorded, ChatOutcome.CANCELLED, startedAt))
                    .onErrorResume(error -> {
                        record(responseRecorded, ChatOutcome.ERROR, startedAt);
                        return failed(command, error, firstTokenSeen.get());
                    })).contextWrite(context -> correlation(context, command, conversation.orElse(null)));
        });
    }

    /**
     * The events of the turn before {@code done}. A message that is only a courtesy is answered at once, before the
     * history is read and without any search (LAB-114); anything else follows the grounded flow.
     *
     * @param conversation the conversation of the request, or {@code null} when it has none (no memory)
     */
    private Flux<ChatEvent> turn(StreamChatCommand command, ConversationId conversation, TurnTrace trace,
            long startedAt, AtomicInteger fragments, AtomicBoolean firstTokenSeen, AtomicBoolean fixedMessageAnswer,
            AtomicReference<List<String>> deliveredDocuments, StringBuilder answerText) {
        if (smallTalk.handles(command.message())) {
            return smallTalkTurn(command, trace, fragments, firstTokenSeen, answerText);
        }
        Mono<HistorySelection> selected = conversation == null ? Mono.just(HistorySelection.empty())
                : history.load(conversation, command.requestId());
        return selected
                .flatMapMany(selection -> {
                    trace.historyTurns(selection.turns().size());
                    return route(command, selection, trace)
                            .flatMap(route -> retrieveContext(command, selection, route, trace))
                            .flatMapMany(context -> {
                                deliveredDocuments.set(ConversationTurn.documentIdsOf(context));
                                fixedMessageAnswer.set(answersWithFixedMessage(context));
                                if (fixedMessageAnswer.get()) {
                                    trace.fixedMessageAnswer();
                                }
                                return events(command, selection.turns(), context, startedAt, fragments,
                                        firstTokenSeen, fixedMessageAnswer, answerText);
                            });
                });
    }

    /**
     * The answer to a courtesy: tokens only, no sources. The log carries the length of the message, never its text.
     */
    private Flux<ChatEvent> smallTalkTurn(StreamChatCommand command, TurnTrace trace, AtomicInteger fragments,
            AtomicBoolean firstTokenSeen, StringBuilder answerText) {
        metrics.recordTurn(TurnKind.SMALL_TALK);
        trace.smallTalkAnswer();
        LOG.info("Small talk turn: requestId={}, messageLength={}", command.requestId(), command.message().length());
        return smallTalk.reply(command.message())
                .doOnNext(answerText::append)
                .map(content -> {
                    firstTokenSeen.set(true);
                    fragments.incrementAndGet();
                    return new TokenEvent(content);
                });
    }

    /**
     * The tokens of the answer and, just before the first one, the sources it is generated from. Sending them with the
     * first token and not earlier keeps a model that fails before answering a plain error response, as in LAB-12.
     * The text of the answer is gathered so that, once complete, it can be stored as part of the conversation.
     */
    private Flux<ChatEvent> events(StreamChatCommand command, List<ConversationTurn> turns,
            List<ContextFragment> context, long startedAt, AtomicInteger fragments, AtomicBoolean firstTokenSeen,
            AtomicBoolean fixedMessageAnswer, StringBuilder answerText) {
        Optional<SourcesEvent> sources = sourcesOf(context);
        AtomicBoolean sourcesPending = new AtomicBoolean(sources.isPresent());
        CitationTracker citations = new CitationTracker();
        return answer(command, turns, context)
                .doOnNext(citations::append)
                .doOnNext(answerText::append)
                .doOnNext(content -> {
                    // The configured message is not a model token: timing it would mix ~0 ms replies into the
                    // model's first-token latency. It is still counted by the context and response metrics.
                    if (firstTokenSeen.compareAndSet(false, true) && !fixedMessageAnswer.get()) {
                        metrics.recordFirstToken(elapsedSince(startedAt));
                    }
                })
                .concatMapIterable(content -> {
                    fragments.incrementAndGet();
                    ChatEvent token = new TokenEvent(content);
                    if (sourcesPending.compareAndSet(true, false) && sources.isPresent()) {
                        return List.of(sources.get(), token);
                    }
                    return List.of(token);
                })
                .doOnComplete(() -> sources.ifPresent(event -> recordCitations(command, event, citations)));
    }

    /**
     * Whether the answer cites the sources it was given. Only a completed answer with context and some text is
     * judged. The log carries counts, never the question, the answer or the fragments.
     */
    private void recordCitations(StreamChatCommand command, SourcesEvent sources, CitationTracker citations) {
        if (citations.isEmpty()) {
            return;
        }
        CitationTracker.Summary summary = citations.summarize(sources.sources().size());
        metrics.recordCitations(summary.outcome());
        if (summary.outcome() == CitationOutcome.INVALID) {
            LOG.warn("The answer cites sources it was not given: requestId={}, valid={}, invalid={}, sources={}",
                    command.requestId(), summary.valid(), summary.invalid(), sources.sources().size());
        }
    }

    /** What a citation {@code [n]} points at: the fragments handed to the model, numbered in that order. */
    private static Optional<SourcesEvent> sourcesOf(List<ContextFragment> context) {
        if (context.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new SourcesEvent(IntStream.range(0, context.size())
                .mapToObj(index -> AnswerSource.of(index, context.get(index)))
                .toList()));
    }

    /** Without useful context the answer may be the configured message, and then the model is not called at all. */
    private Flux<String> answer(StreamChatCommand command, List<ConversationTurn> turns,
            List<ContextFragment> context) {
        if (answersWithFixedMessage(context)) {
            return Flux.just(ragProperties.noContextMessage());
        }
        return chatModel.streamAnswer(command.message(), turns, context);
    }

    /**
     * The last event. A finished answer is stored before {@code done} is sent, so the follow-up the customer writes
     * after seeing {@code done} always finds this turn. A failed or cancelled answer never gets here, and an answer
     * with no text is not a turn.
     *
     * @param conversation the conversation of the request, or {@code null} when it has none (no memory)
     */
    private Mono<ChatEvent> finish(StreamChatCommand command, ConversationId conversation, StringBuilder answerText,
            AtomicInteger fragments, List<String> deliveredDocuments) {
        Mono<ChatEvent> done = Mono.fromSupplier(() -> new DoneEvent(fragments.get()));
        if (conversation == null || answerText.toString().isBlank()) {
            return done;
        }
        return history.save(conversation, command.requestId(), command.message(), answerText.toString(),
                        deliveredDocuments)
                .map(turnId -> (ChatEvent) new DoneEvent(fragments.get(), turnId.isBlank() ? null : turnId))
                .switchIfEmpty(done);
    }

    private boolean answersWithFixedMessage(List<ContextFragment> context) {
        return context.isEmpty() && ragProperties.noContextMode() == NoContextMode.FIXED_MESSAGE;
    }

    private void validate(StreamChatCommand command) {
        String message = command.message();
        if (message == null || message.isBlank() || message.length() > properties.maxMessageLength()) {
            LOG.warn("Chat request rejected: requestId={}, code={}", command.requestId(),
                    ResponseCodeEnum.INVALID_CHAT_MESSAGE.getCode());
            throw ExceptionUtil.business(ResponseCodeEnum.INVALID_CHAT_MESSAGE);
        }
    }

    /**
     * The fragments the answer may rely on. A failure of the search is counted here and travels on as the flux's
     * error, which {@code failed} logs once: the answer is never generated as if the context had been there.
     */
    private Mono<List<ContextFragment>> retrieveContext(StreamChatCommand command, HistorySelection selection,
            Route route, TurnTrace trace) {
        long startedAt = System.nanoTime();
        AtomicInteger candidatesFound = new AtomicInteger();
        AtomicBoolean relaxed = new AtomicBoolean();
        AtomicReference<RetrievedContext> lastSearch = new AtomicReference<>();
        RerankScope rerank = new RerankScope(command.message(), new AtomicReference<>());
        IntentFilterMapper.RoutingPlan plan = route.plan();
        double threshold = plan == null ? ragProperties.similarityThreshold() : plan.similarityThreshold();

        Mono<RewrittenQueryPlan> queryPlanMono = prepareQueryPlan(command, selection, route);
        return queryPlanMono.flatMap(queryPlan -> {
            String searchText = queryPlan.standaloneQuery();
            Consumer<Throwable> searchFailed = error -> {
                metrics.recordContext(ContextOutcome.FAILED, 0, elapsedSince(startedAt));
                trace.retrieval(new RetrievalTrace(searchText, 0, List.of(), true), elapsedSince(startedAt));
            };
            return searchQueries(queryPlan.queries(), plan == null ? null : plan.initialFilter(), threshold,
                    candidatesFound, lastSearch, rerank, searchFailed)
                    .flatMap(selected -> selected.isEmpty() && plan != null && plan.relaxedFilter() != null
                            ? relax(searchText, plan, threshold, candidatesFound, lastSearch, rerank, relaxed,
                                    searchFailed)
                            : Mono.just(selected))
                    .doOnNext(selected -> {
                        recordContext(command, selected, candidatesFound.get(), startedAt);
                        RetrievedContext answered = lastSearch.get();
                        if (answered != null && answered.mode() == SearchMode.HYBRID) {
                            trace.retrievalMode(answered.mode(), answered.degraded(), answered.vectorCandidates(),
                                    answered.lexicalCandidates());
                        }
                        if (rerank.last().get() != null) {
                            trace.rerank(rerank.last().get());
                        }
                        if (plan != null) {
                            trace.retrievalFilter(plan.initialFilter().sourceType(),
                                    plan.initialFilter().hasSecondaryFilters(), relaxed.get());
                        }
                        trace.retrieval(new RetrievalTrace(searchText, candidatesFound.get(), selected, false),
                                elapsedSince(startedAt));
                    });
        });
    }

    private Mono<RewrittenQueryPlan> prepareQueryPlan(StreamChatCommand command, HistorySelection selection,
            Route route) {
        boolean enabled = queryPreparation != null
                && (Boolean.TRUE.equals(queryRewriteProperties.rewriteEnabled())
                        || Boolean.TRUE.equals(queryRewriteProperties.multiQueryEnabled()));
        if (!enabled) {
            String searchText = history.searchText(command.message(), selection, route.carryContext());
            return Mono.just(RewrittenQueryPlan.single(command.message(), searchText, null));
        }
        List<ConversationTurn> turns = route.carryContext() ? selection.turns() : List.of();
        return queryPreparation.prepare(command.message(), turns);
    }

    private Mono<List<ContextFragment>> searchQueries(List<String> queries, RetrievalFilterCriteria filter,
            double threshold, AtomicInteger candidatesFound, AtomicReference<RetrievedContext> lastSearch,
            RerankScope rerank, Consumer<Throwable> searchFailed) {
        if (queries.size() == 1) {
            return search(queries.get(0), filter, threshold, candidatesFound, lastSearch, rerank, searchFailed);
        }
        return Flux.fromIterable(queries)
                .flatMap(q -> found(q, filter)
                        .defaultIfEmpty(RetrievedContext.vector(List.of()))
                        .map(QuerySearchOutcome::success)
                        .onErrorResume(err -> Mono.just(QuerySearchOutcome.failure(err))))
                .collectList()
                .flatMap(outcomes -> {
                    List<RetrievedContext> successes = outcomes.stream()
                            .filter(o -> o.error() == null)
                            .map(QuerySearchOutcome::context)
                            .toList();
                    int failedCount = outcomes.size() - successes.size();
                    if (successes.isEmpty()) {
                        Throwable firstError = outcomes.get(0).error();
                        searchFailed.accept(firstError);
                        return Mono.error(firstError);
                    }
                    if (failedCount > 0) {
                        LOG.warn("Partial multi-query retrieval failure: succeeded={}, failed={}",
                                successes.size(), failedCount);
                    }
                    QueryFusion.FusionOutcome fused = QueryFusion.fuse(
                            successes.stream().map(RetrievedContext::fragments).toList(),
                            queryRewriteProperties.rrfK(),
                            retrievalLimit());
                    metrics.recordMultiQueryFusion(
                            fused.totalCandidatesBeforeDedup(), fused.fragments().size(), failedCount);
                    RetrievedContext combined = combineMetadata(successes, fused.fragments());
                    candidatesFound.set(combined.fragments().size());
                    lastSearch.set(combined);
                    metrics.recordRetrievalSearch(combined.mode(), combined.degraded());
                    return choose(combined, threshold, rerank);
                });
    }

    private static RetrievedContext combineMetadata(List<RetrievedContext> contexts, List<ContextFragment> fused) {
        boolean anyHybrid = contexts.stream().anyMatch(c -> c.mode() == SearchMode.HYBRID);
        if (!anyHybrid) {
            return RetrievedContext.vector(fused);
        }
        boolean anyDegraded = contexts.stream().anyMatch(RetrievedContext::degraded);
        int vectorCount = contexts.stream().mapToInt(RetrievedContext::vectorCandidates).sum();
        int lexicalCount = contexts.stream().mapToInt(RetrievedContext::lexicalCandidates).sum();
        return new RetrievedContext(fused, SearchMode.HYBRID, anyDegraded, vectorCount, lexicalCount);
    }

    private record QuerySearchOutcome(RetrievedContext context, Throwable error) {
        static QuerySearchOutcome success(RetrievedContext context) {
            return new QuerySearchOutcome(context, null);
        }

        static QuerySearchOutcome failure(Throwable error) {
            return new QuerySearchOutcome(null, error);
        }
    }

    /** One search and the selection of its fragments; a plain knowledge search is the one of before LAB-36. */
    private Mono<List<ContextFragment>> search(String searchText, RetrievalFilterCriteria filter, double threshold,
            AtomicInteger candidatesFound, AtomicReference<RetrievedContext> lastSearch, RerankScope rerank,
            Consumer<Throwable> searchFailed) {
        return found(searchText, filter)
                .doOnError(searchFailed)
                .defaultIfEmpty(RetrievedContext.vector(List.of()))
                .doOnNext(candidates -> {
                    candidatesFound.set(candidates.fragments().size());
                    lastSearch.set(candidates);
                    metrics.recordRetrievalSearch(candidates.mode(), candidates.degraded());
                })
                .flatMap(candidates -> choose(candidates, threshold, rerank));
    }

    /**
     * What reaches the model from a search. Without reranking it is the plain selection of before LAB-38. With it, the
     * candidates that are similar enough are reordered by the cross-encoder, which is asked about what the customer
     * wrote (not the rewritten queries), and only the best ones go on to the repeated-text and character budget checks;
     * the threshold is not applied again because the reranker's score is not a similarity (specs/LAB-38, research R7).
     */
    private Mono<List<ContextFragment>> choose(RetrievedContext candidates, double threshold, RerankScope rerank) {
        if (!rerankEnabled()) {
            return Mono.just(contextSelector.select(candidates, threshold, ragProperties.maxContextCharacters()));
        }
        return candidateReranker.rerank(rerank.question(), contextSelector.qualify(candidates, threshold))
                .doOnNext(rerank.last()::set)
                .map(outcome -> contextSelector.select(outcome.fragments(), 0, ragProperties.maxContextCharacters()));
    }

    private boolean rerankEnabled() {
        return candidateReranker != null && rerankProperties.isEnabled();
    }

    /** Fragments asked of the search: the pool the reranker chooses from, or the final number when it is off. */
    private int retrievalLimit() {
        return rerankEnabled() ? rerankProperties.candidatePoolSize() : ragProperties.topK();
    }

    /** The question the reranker is asked about and the last outcome of the step, for the trace. */
    private record RerankScope(String question, AtomicReference<RerankOutcome> last) {
    }

    /**
     * The vector search goes through the same calls as before LAB-35; only the hybrid one asks for the mode, so the
     * default configuration changes nothing in the request, the answer or the doubles the tests rely on.
     */
    private Mono<RetrievedContext> found(String searchText, RetrievalFilterCriteria filter) {
        if (ragProperties.searchMode() == SearchMode.HYBRID) {
            return knowledgeContext.retrieveContext(searchText, retrievalLimit(), filter, SearchMode.HYBRID);
        }
        Mono<List<ContextFragment>> fragments = filter == null || filter.isDefaultKnowledge()
                ? knowledgeContext.retrieve(searchText, retrievalLimit())
                : knowledgeContext.retrieve(searchText, retrievalLimit(), filter);
        return fragments.map(RetrievedContext::vector);
    }

    /**
     * The single relaxation allowed when the filtered search left nothing useful: the same {@code sourceType} without
     * the secondary filters the plan marks as droppable. It never crosses from the catalog to the policies.
     */
    private Mono<List<ContextFragment>> relax(String searchText, IntentFilterMapper.RoutingPlan plan,
            double threshold, AtomicInteger candidatesFound, AtomicReference<RetrievedContext> lastSearch,
            RerankScope rerank, AtomicBoolean relaxed, Consumer<Throwable> searchFailed) {
        relaxed.set(true);
        QueryIntent intent = plan.effectiveClassification().intent();
        return search(searchText, plan.relaxedFilter(), threshold, candidatesFound, lastSearch, rerank, searchFailed)
                .doOnNext(selected -> metrics.recordIntentFilterRelaxation(intent, !selected.isEmpty()));
    }

    /**
     * What the turn is searched with. Without a classifier installed the turn is the legacy one. Otherwise the intent
     * of the message is classified within {@code classifier-timeout}; any failure, timeout or low confidence ends as the
     * safe knowledge search without secondary filters, never as an error of the turn (specs/LAB-36).
     */
    private Mono<Route> route(StreamChatCommand command, HistorySelection selection, TurnTrace trace) {
        if (intentClassifier == null || intentMapper == null) {
            return Mono.just(Route.LEGACY);
        }
        double defaultThreshold = ragProperties.similarityThreshold();
        if (!routing.enabled()) {
            return Mono.just(finishRoute(intentMapper.map(null, defaultThreshold), null, Duration.ZERO, trace));
        }
        long startedAt = System.nanoTime();
        boolean shortFollowUp = history.isShortFollowUp(command.message(), selection);
        if (intentClassifier.resolvesPreviousIntent()) {
            return classifyWithPrevious(new IntentClassificationRequest(command.message(), null, shortFollowUp,
                    history.lastTopicalQuestion(selection).orElse(null)))
                    .map(classification -> finishRoute(intentMapper.map(classification, defaultThreshold),
                            classification.previousIntent(), elapsedSince(startedAt), trace));
        }
        return previousIntent(selection)
                .flatMap(previous -> classify(new IntentClassificationRequest(command.message(),
                        previous.orElse(null), shortFollowUp))
                        .map(classification -> finishRoute(intentMapper.map(classification, defaultThreshold),
                                previous.orElse(null), elapsedSince(startedAt), trace)));
    }

    /**
     * The intent of the message and of the question before it, asked in one call: a classifier that costs a network
     * trip answers both together (specs/LAB-121, research R2). The wait and the failures are handled as in {@link
     * #classify}.
     */
    private Mono<IntentClassification> classifyWithPrevious(IntentClassificationRequest request) {
        return guarded(Mono.defer(() -> intentClassifier.classifyAll(List.of(request)))
                .map(results -> results.get(0)));
    }

    private Route finishRoute(IntentFilterMapper.RoutingPlan plan, QueryIntent previous, Duration elapsed,
            TurnTrace trace) {
        IntentClassification effective = plan.effectiveClassification();
        metrics.recordIntentClassification(effective);
        if (routing.enabled()) {
            metrics.recordIntentClassificationDuration(effective.isFallback() ? null : effective.intent(), elapsed,
                    effective.classifierId());
        }
        trace.intentRouting(effective);
        boolean intentChanged = !effective.isFallback() && previous != null && previous != effective.intent();
        return new Route(plan, !intentChanged);
    }

    /**
     * The intent of the last real question of the conversation, to tell a change of subject from a follow-up. An
     * unknown one (no history, low confidence, any failure) is empty and the earlier questions are carried as before.
     */
    private Mono<Optional<QueryIntent>> previousIntent(HistorySelection selection) {
        return history.lastTopicalQuestion(selection)
                .map(question -> classify(new IntentClassificationRequest(question, null, false))
                        .map(classification -> classification.isFallback()
                                || classification.confidence() < routing.effectiveConfidenceThreshold()
                                ? Optional.<QueryIntent>empty() : Optional.of(classification.intent())))
                .orElseGet(() -> Mono.just(Optional.empty()));
    }

    /** The classification, or the fallback that routes to the knowledge base when the classifier fails or is slow. */
    private Mono<IntentClassification> classify(IntentClassificationRequest request) {
        return guarded(Mono.defer(() -> intentClassifier.classify(request)));
    }

    /** The call under the classifier timeout, with every failure turned into the fallback of the knowledge search. */
    private Mono<IntentClassification> guarded(Mono<IntentClassification> call) {
        boolean remote = routing.classifier() == ClassifierProvider.MODEL;
        return call
                .timeout(routing.classifierTimeout())
                .doOnSuccess(classification -> recordCall(remote, classification == null ? "error" : "ok"))
                .onErrorResume(error -> {
                    IntentFallbackReason reason = error instanceof TimeoutException
                            ? IntentFallbackReason.TIMEOUT : IntentFallbackReason.ERROR;
                    String kind = error instanceof IntentClassifierException failure
                            ? failure.kind().tagValue() : error.getClass().getSimpleName();
                    LOG.warn("The intent classifier failed, routing to the knowledge base: reason={}, kind={}",
                            reason, kind);
                    recordCall(remote, resultOf(error));
                    return Mono.just(new IntentClassification(QueryIntent.POLICY, 0.0,
                            IntentRoutingConstants.UNKNOWN_CLASSIFIER_ID, reason, IntentFilterHints.empty()));
                })
                .defaultIfEmpty(new IntentClassification(QueryIntent.POLICY, 0.0,
                        IntentRoutingConstants.UNKNOWN_CLASSIFIER_ID, IntentFallbackReason.ERROR,
                        IntentFilterHints.empty()));
    }

    private void recordCall(boolean remote, String result) {
        if (remote) {
            metrics.recordIntentClassifierCall(result);
        }
    }

    /** The closed vocabulary of the call counter: the kind of the failure, {@code timeout}, or {@code error}. */
    private static String resultOf(Throwable error) {
        if (error instanceof TimeoutException) {
            return "timeout";
        }
        return error instanceof IntentClassifierException failure ? failure.kind().tagValue() : "error";
    }

    /**
     * How a turn is searched: the plan of its intent (none for the legacy turn) and whether the earlier questions of the
     * conversation go before the message, which a change of intent stops.
     */
    private record Route(IntentFilterMapper.RoutingPlan plan, boolean carryContext) {
        static final Route LEGACY = new Route(null, true);
    }

    private void recordContext(StreamChatCommand command, List<ContextFragment> selected, int candidates,
            long startedAt) {
        ContextOutcome outcome = selected.isEmpty() ? ContextOutcome.NO_CONTEXT : ContextOutcome.WITH_CONTEXT;
        metrics.recordContext(outcome, selected.size(), elapsedSince(startedAt));
        metrics.recordTurn(selected.isEmpty() ? TurnKind.NO_CONTEXT : TurnKind.WITH_CONTEXT);
        double bestScore = selected.stream().mapToDouble(ContextFragment::score).max().orElse(0.0);
        if (selected.isEmpty()) {
            LOG.warn("No context for the answer: requestId={}, candidates={}, outcome={}", command.requestId(),
                    candidates, outcome.tagValue());
        } else {
            LOG.info("Context retrieved: requestId={}, candidates={}, delivered={}, bestScore={}, outcome={}",
                    command.requestId(), candidates, selected.size(), bestScore, outcome.tagValue());
        }
    }

    /** The ids the model gateway logs next to each call, so its logs can be crossed with ours (LAB-84, FR-025). */
    private static Context correlation(Context context, StreamChatCommand command, ConversationId conversation) {
        Context correlated = command.requestId() == null ? context
                : context.put(GatewayHeaders.REQUEST_ID_CONTEXT_KEY, command.requestId());
        Context withConversation = conversation == null ? correlated
                : correlated.put(GatewayConstants.CONVERSATION_ID_CONTEXT_KEY, conversation.value());
        return command.promptOverrides().isEmpty() ? withConversation
                : withConversation.put(PromptConstants.OVERRIDES_CONTEXT_KEY, command.promptOverrides());
    }

    /** Before the first fragment the failure is the flux's error (an HTTP error); afterwards it is a last event. */
    private Flux<ChatEvent> failed(StreamChatCommand command, Throwable error, boolean streamStarted) {
        ResponseCodeEnum code = codeOf(error, streamStarted);
        LOG.warn("Chat answer failed: requestId={}, code={}, streamStarted={}", command.requestId(), code.getCode(),
                streamStarted, error);
        if (!streamStarted) {
            return Flux.error(error);
        }
        return Flux.just(new ErrorEvent(code.getCode(), code.getDefaultMessage()));
    }

    /** A model failure means "unavailable" before the first fragment and "broke half-way" after it. */
    private ResponseCodeEnum codeOf(Throwable error, boolean streamStarted) {
        if (error instanceof ChatModelException) {
            return streamStarted ? ResponseCodeEnum.CHAT_STREAM_FAILED : ResponseCodeEnum.CHAT_MODEL_UNAVAILABLE;
        }
        return error instanceof HelpdeskException typed ? typed.getResponseCode() : ResponseCodeEnum.CHAT_STREAM_FAILED;
    }

    /** A response is recorded once, whichever of completion, failure or cancellation happens first. */
    private void record(AtomicBoolean responseRecorded, ChatOutcome outcome, long startedAt) {
        if (responseRecorded.compareAndSet(false, true)) {
            metrics.recordResponse(outcome, elapsedSince(startedAt));
        }
    }

    private Duration elapsedSince(long startedAt) {
        return Duration.ofNanos(System.nanoTime() - startedAt);
    }
}

package com.shoplab.chat.infrastructure.out.metrics;

import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.constants.ChatConstants;
import com.shoplab.chat.domain.model.enums.ChatOutcome;
import com.shoplab.chat.domain.model.enums.CitationOutcome;
import com.shoplab.chat.domain.model.enums.ContextOutcome;
import com.shoplab.chat.domain.model.enums.FeedbackRating;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.MemoryOperation;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import com.shoplab.chat.domain.model.enums.QueryRewriteFallbackReason;
import com.shoplab.chat.domain.model.enums.RerankFallbackReason;
import com.shoplab.chat.domain.model.enums.SearchMode;
import com.shoplab.chat.domain.model.enums.TurnKind;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Locale;
import org.springframework.stereotype.Component;

/** Chat metrics on the Prometheus registry from LAB-102; the only tag has a fixed set of values. */
@Component
public class MicrometerChatMetrics implements ChatMetricsPort {

    private final MeterRegistry registry;
    private final Timer firstToken;
    private final DistributionSummary contextFragments;
    private final DistributionSummary historyMessages;
    private final Counter historyTrimmed;

    public MicrometerChatMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.firstToken = Timer.builder(ChatConstants.FIRST_TOKEN_METRIC)
                .description("Time from receiving the chat request to the first token")
                .publishPercentileHistogram()
                .register(registry);
        this.contextFragments = DistributionSummary.builder(ChatConstants.CONTEXT_FRAGMENTS_METRIC)
                .description("Fragments of context handed to the model for one answer")
                .register(registry);
        this.historyMessages = DistributionSummary.builder(ChatConstants.HISTORY_MESSAGES_METRIC)
                .description("Messages of the conversation history handed to the model for one answer")
                .register(registry);
        this.historyTrimmed = Counter.builder(ChatConstants.HISTORY_TRIMMED_METRIC)
                .description("Answers for which part of the conversation history was left out by the limits")
                .register(registry);
    }

    @Override
    public void recordFirstToken(Duration elapsed) {
        firstToken.record(elapsed);
    }

    @Override
    public void recordResponse(ChatOutcome outcome, Duration elapsed) {
        Timer.builder(ChatConstants.RESPONSE_METRIC)
                .description("Duration of a chat response by outcome")
                .tag(ChatConstants.OUTCOME_TAG, outcome.tagValue())
                .publishPercentileHistogram()
                .register(registry)
                .record(elapsed);
    }

    @Override
    public void recordTurn(TurnKind kind) {
        Counter.builder(ChatConstants.TURNS_METRIC)
                .description("Chat turns attended, by kind: small talk, with context or without context")
                .tag(ChatConstants.KIND_TAG, kind.tagValue())
                .register(registry)
                .increment();
    }

    @Override
    public void recordContext(ContextOutcome outcome, int fragments, Duration elapsed) {
        Timer.builder(ChatConstants.CONTEXT_RETRIEVAL_METRIC)
                .description("Time to retrieve and select the context of an answer, by outcome")
                .tag(ChatConstants.OUTCOME_TAG, outcome.tagValue())
                .publishPercentileHistogram()
                .register(registry)
                .record(elapsed);
        if (outcome != ContextOutcome.FAILED) {
            contextFragments.record(fragments);
        }
    }

    @Override
    public void recordCitations(CitationOutcome outcome) {
        Counter.builder(ChatConstants.CITATIONS_METRIC)
                .description("Answers given with context, by the quality of their citations")
                .tag(ChatConstants.OUTCOME_TAG, outcome.tagValue())
                .register(registry)
                .increment();
    }

    @Override
    public void recordHistory(int messages, boolean trimmed) {
        historyMessages.record(messages);
        if (trimmed) {
            historyTrimmed.increment();
        }
    }

    @Override
    public void recordMemoryFailure(MemoryOperation operation) {
        Counter.builder(ChatConstants.MEMORY_FAILURES_METRIC)
                .description("Failures of the conversation memory, by operation")
                .tag(ChatConstants.OPERATION_TAG, operation.tagValue())
                .register(registry)
                .increment();
    }

    @Override
    public void recordIntentClassification(IntentClassification classification) {
        Counter.builder(ChatConstants.INTENT_CLASSIFICATIONS_METRIC)
                .description("Intent classifications of chat turns by intent, outcome and classifier")
                .tag(ChatConstants.INTENT_TAG, classification.intent().name().toLowerCase(Locale.ROOT))
                .tag(ChatConstants.OUTCOME_TAG, intentOutcome(classification.fallbackReason()))
                .tag(ChatConstants.CLASSIFIER_TAG, classification.classifierId())
                .register(registry)
                .increment();
    }

    @Override
    public void recordIntentFilterRelaxation(QueryIntent intent, boolean applied) {
        Counter.builder(ChatConstants.INTENT_FILTER_RELAXATIONS_METRIC)
                .description("Single-step filter relaxations within the same source type, by intent and result")
                .tag(ChatConstants.INTENT_TAG, intent.name().toLowerCase(Locale.ROOT))
                .tag(ChatConstants.OUTCOME_TAG, applied ? "applied" : "exhausted")
                .register(registry)
                .increment();
    }

    @Override
    public void recordIntentClassificationDuration(QueryIntent intent, Duration elapsed, String classifier) {
        Timer.builder(ChatConstants.INTENT_CLASSIFICATION_DURATION_METRIC)
                .description("Time to classify the intent of a chat turn")
                .tag(ChatConstants.INTENT_TAG, intent == null ? "fallback" : intent.name().toLowerCase(Locale.ROOT))
                .tag(ChatConstants.CLASSIFIER_TAG, classifier)
                .publishPercentileHistogram()
                .register(registry)
                .record(elapsed);
    }

    @Override
    public void recordIntentClassifierCall(String result) {
        Counter.builder(ChatConstants.INTENT_CLASSIFIER_CALLS_METRIC)
                .description("Calls to the remote intent classifier by result")
                .tag(ChatConstants.RESULT_TAG, result)
                .register(registry)
                .increment();
    }

    /** The outcome tag has a closed set of values: matched, the four fallbacks of the contract, or disabled. */
    private static String intentOutcome(IntentFallbackReason reason) {
        return switch (reason) {
            case NONE -> "matched";
            case LOW_CONFIDENCE -> "fallback_low_confidence";
            case ERROR -> "fallback_error";
            case TIMEOUT -> "fallback_timeout";
            case DISABLED -> "disabled";
            case UNMAPPED_CLASS -> "fallback_unmapped_class";
        };
    }

    @Override
    public void recordRetrievalSearch(SearchMode mode, boolean degraded) {
        Counter.builder(ChatConstants.RETRIEVAL_SEARCH_METRIC)
                .description("Searches for context by mode and whether the hybrid search answered with one branch")
                .tag(ChatConstants.MODE_TAG, mode.reportValue())
                .tag(ChatConstants.DEGRADED_TAG, String.valueOf(degraded))
                .register(registry)
                .increment();
    }

    @Override
    public void recordFeedback(FeedbackRating rating) {
        Counter.builder(ChatConstants.FEEDBACK_METRIC)
                .description("Customer ratings recorded or updated on assistant answers, by rating")
                .tag(ChatConstants.RATING_TAG, rating.tagValue())
                .register(registry)
                .increment();
    }

    @Override
    public void recordFeedbackPromoted() {
        Counter.builder(ChatConstants.FEEDBACK_PROMOTED_METRIC)
                .description("Negative feedback answers promoted to golden dataset cases")
                .register(registry)
                .increment();
    }

    @Override
    public void recordQueryRewrite(Duration elapsed, boolean rewritten, boolean multiQueryUsed, int queryCount,
            QueryRewriteFallbackReason fallbackReason) {
        String outcome = fallbackReason == null
                ? (rewritten ? "rewritten" : (multiQueryUsed ? "expanded" : "unchanged"))
                : "fallback_" + fallbackReason.name().toLowerCase(Locale.ROOT);
        Timer.builder(ChatConstants.QUERY_REWRITE_DURATION_METRIC)
                .description("Duration of query rewriting and multi-query expansion")
                .tag(ChatConstants.OUTCOME_TAG, outcome)
                .publishPercentileHistogram()
                .register(registry)
                .record(elapsed);
        Counter.builder(ChatConstants.QUERY_REWRITE_METRIC)
                .description("Query rewrite executions by outcome")
                .tag(ChatConstants.OUTCOME_TAG, outcome)
                .register(registry)
                .increment();
        DistributionSummary.builder(ChatConstants.QUERY_REWRITE_QUERIES_METRIC)
                .description("Number of queries executed per turn after rewriting/expansion")
                .register(registry)
                .record(queryCount);
    }

    @Override
    public void recordMultiQueryFusion(int beforeDedup, int afterDedup, int failedQueries) {
        DistributionSummary.builder(ChatConstants.MULTI_QUERY_BEFORE_DEDUP_METRIC)
                .description("Candidate fragments retrieved across multi-query calls before deduplication")
                .register(registry)
                .record(beforeDedup);
        DistributionSummary.builder(ChatConstants.MULTI_QUERY_AFTER_DEDUP_METRIC)
                .description("Candidate fragments after deduplication and RRF fusion")
                .register(registry)
                .record(afterDedup);
        if (failedQueries > 0) {
            Counter.builder(ChatConstants.MULTI_QUERY_PARTIAL_FAILURES_METRIC)
                    .description("Individual query failures inside multi-query turns where at least one query succeeded")
                    .register(registry)
                    .increment(failedQueries);
        }
    }

    @Override
    public void recordRerank(Duration elapsed, RerankFallbackReason fallbackReason, int sent, int delivered) {
        String outcome = fallbackReason == null ? "ok" : fallbackReason.name().toLowerCase(Locale.ROOT);
        Timer.builder(ChatConstants.RERANK_DURATION_METRIC)
                .description("Duration of the reranking step, including the wait of a call that fell back")
                .tag(ChatConstants.OUTCOME_TAG, outcome)
                .publishPercentileHistogram()
                .register(registry)
                .record(elapsed);
        DistributionSummary.builder(ChatConstants.RERANK_CANDIDATES_METRIC)
                .description("Candidates sent to the reranker")
                .register(registry)
                .record(sent);
        DistributionSummary.builder(ChatConstants.RERANK_DELIVERED_METRIC)
                .description("Fragments kept after the reranking step")
                .register(registry)
                .record(delivered);
    }
}

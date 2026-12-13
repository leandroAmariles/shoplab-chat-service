package com.shoplab.chat.application.port.out;

import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.enums.ChatOutcome;
import com.shoplab.chat.domain.model.enums.CitationOutcome;
import com.shoplab.chat.domain.model.enums.ContextOutcome;
import com.shoplab.chat.domain.model.enums.FeedbackRating;
import com.shoplab.chat.domain.model.enums.MemoryOperation;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import com.shoplab.chat.domain.model.enums.QueryRewriteFallbackReason;
import com.shoplab.chat.domain.model.enums.RerankFallbackReason;
import com.shoplab.chat.domain.model.enums.SearchMode;
import com.shoplab.chat.domain.model.enums.TurnKind;
import java.time.Duration;

public interface ChatMetricsPort {

    void recordFirstToken(Duration elapsed);

    void recordResponse(ChatOutcome outcome, Duration elapsed);

    /** Retrieving and selecting the context of one answer: how it ended, fragments handed over, time taken. */
    void recordContext(ContextOutcome outcome, int fragments, Duration elapsed);

    /** How well one answer given with context cites its sources: counted once per completed answer. */
    void recordCitations(CitationOutcome outcome);

    /** The history handed to the model for one answer: its messages, and whether some turns were left out. */
    void recordHistory(int messages, boolean trimmed);

    /** A turn attended by the chat, counted once by its kind; a failed retrieval is not a kind (LAB-114). */
    void recordTurn(TurnKind kind);

    /** The conversation memory failed while reading or writing. */
    void recordMemoryFailure(MemoryOperation operation);

    /**
     * The intent chosen for a turn, counted once by intent, outcome (matched or the reason of the fallback) and
     * classifier (specs/LAB-36). Never the message.
     */
    default void recordIntentClassification(IntentClassification classification) {
        // optional in test doubles
    }

    /** A retrieval with no fragments was retried once with the relaxed filter; {@code applied} says it found some. */
    default void recordIntentFilterRelaxation(QueryIntent intent, boolean applied) {
        // optional in test doubles
    }

    /** Time to classify the intent of a turn; {@code intent} is {@code null} when the turn fell back. */
    default void recordIntentClassificationDuration(QueryIntent intent, Duration elapsed) {
        recordIntentClassificationDuration(intent, elapsed, "unknown");
    }

    /** The same time, by the classifier that gave the answer (specs/LAB-121). */
    default void recordIntentClassificationDuration(QueryIntent intent, Duration elapsed, String classifier) {
        // optional in test doubles
    }

    /**
     * A call to the remote intent classifier finished (specs/LAB-121): {@code result} is {@code ok} or the closed kind
     * of the failure ({@code timeout}, {@code not_ready}, {@code rejected}, {@code server_error},
     * {@code invalid_response}, {@code error}). Never text.
     */
    default void recordIntentClassifierCall(String result) {
        // optional in test doubles
    }

    /** A search for context finished; {@code degraded} is only ever true in {@code HYBRID} mode (specs/LAB-35). */
    default void recordRetrievalSearch(SearchMode mode, boolean degraded) {
        // optional in test doubles
    }

    /** A customer rating (UP or DOWN) was recorded or updated in {@code chat.feedback}. */
    default void recordFeedback(FeedbackRating rating) {
        // optional in test doubles
    }

    /** A negative feedback turn was promoted to a golden dataset case. */
    default void recordFeedbackPromoted() {
        // optional in test doubles
    }

    /** Records query rewriting / multi-query preparation latency, query count, and any fallback (specs/LAB-37). */
    default void recordQueryRewrite(Duration elapsed, boolean rewritten, boolean multiQueryUsed, int queryCount,
            QueryRewriteFallbackReason fallbackReason) {
        // optional in test doubles
    }

    /** Records candidate counts before and after deduplication and any partial query failures (specs/LAB-37). */
    default void recordMultiQueryFusion(int beforeDedup, int afterDedup, int failedQueries) {
        // optional in test doubles
    }

    /**
     * The reranking step of a turn (specs/LAB-38): how long it took, why it kept the order of the search
     * ({@code null} when it used the reranker's), the candidates sent and the fragments handed on.
     */
    default void recordRerank(Duration elapsed, RerankFallbackReason fallbackReason, int sent, int delivered) {
        // optional in test doubles
    }
}

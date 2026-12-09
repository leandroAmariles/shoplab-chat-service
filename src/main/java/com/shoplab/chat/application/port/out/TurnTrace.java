package com.shoplab.chat.application.port.out;

import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.PromptMessage;
import com.shoplab.chat.domain.model.PromptReference;
import com.shoplab.chat.domain.model.RerankOutcome;
import com.shoplab.chat.domain.model.RetrievalTrace;
import com.shoplab.chat.domain.model.ToolCallTrace;
import com.shoplab.chat.domain.model.enums.SearchMode;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * What a turn can report while it runs. No method throws: a failure of the recording must not reach the chat.
 */
public interface TurnTrace {

    /** A trace that ignores everything, for turns that nobody records. */
    TurnTrace NONE = new TurnTrace() {
        @Override
        public void historyTurns(int turns) {
            // nothing is recorded
        }

        @Override
        public void retrieval(RetrievalTrace retrieval, Duration elapsed) {
            // nothing is recorded
        }

        @Override
        public void fixedMessageAnswer() {
            // nothing is recorded
        }

        @Override
        public void smallTalkAnswer() {
            // nothing is recorded
        }

        @Override
        public GenerationScope startGeneration(String model, Map<String, Object> parameters,
                List<PromptMessage> messages) {
            return GenerationScope.NONE;
        }

        @Override
        public void toolCall(ToolCallTrace call, Duration elapsed) {
            // nothing is recorded
        }
    };

    /** Earlier turns of the conversation that went into the prompt. */
    void historyTurns(int turns);

    /** The search for context: what was searched, what was found and what was handed to the model. */
    void retrieval(RetrievalTrace retrieval, Duration elapsed);

    /** The turn is answered with the configured message, without calling the model. */
    void fixedMessageAnswer();

    /** The turn is a courtesy answered without retrieval (LAB-114): there is no search to report. */
    void smallTalkAnswer();

    /**
     * The intent the turn was routed with, with its confidence, classifier and fallback reason (specs/LAB-36). It is
     * told before {@link #retrieval}; a courtesy never reports one.
     */
    default void intentRouting(IntentClassification classification) {
        // nothing is recorded
    }

    /**
     * The filter of the search that {@link #retrieval} reports next: the origin it read, whether secondary predicates
     * were active and whether the single relaxation was needed (specs/LAB-36).
     */
    default void retrievalFilter(String sourceType, boolean applied, boolean relaxed) {
        // nothing is recorded
    }

    /**
     * How the search that {@link #retrieval} reports next was answered. Only a hybrid search tells it: the vector
     * search leaves the trace exactly as it was before LAB-35.
     */
    default void retrievalMode(SearchMode mode, boolean degraded, int vectorCandidates, int lexicalCandidates) {
        // nothing is recorded
    }

    /**
     * What the reranking step did for the search that {@link #retrieval} reports next: counts, the reason it kept the
     * order of the search if it did, and the time (specs/LAB-38). Never a text. A turn that does not rerank never
     * tells it.
     */
    default void rerank(RerankOutcome outcome) {
        // nothing is recorded
    }

    /**
     * The prompts the turn took, with the version of each (LAB-85). The first one is the main prompt, the one the next
     * generation is linked with; it is told before {@link #startGeneration}. Recording nothing is the default, so the
     * implementations and the doubles that do not care about prompts stay as they are.
     *
     * @param used       the prompts of the turn, the main one first
     * @param overridden the request fixed versions instead of the ones labelled for production (an evaluation)
     */
    default void promptsUsed(List<PromptReference> used, boolean overridden) {
        // nothing is recorded
    }

    /** The model is about to be called with these messages. */
    GenerationScope startGeneration(String model, Map<String, Object> parameters, List<PromptMessage> messages);

    /** The model called a tool. */
    void toolCall(ToolCallTrace call, Duration elapsed);
}

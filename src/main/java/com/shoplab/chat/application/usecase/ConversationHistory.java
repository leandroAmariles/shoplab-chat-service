package com.shoplab.chat.application.usecase;

import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.config.MemoryProperties;
import com.shoplab.chat.domain.exception.ConversationMemoryException;
import com.shoplab.chat.domain.model.ConversationId;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.HistorySelection;
import com.shoplab.chat.domain.model.StreamChatCommand;
import com.shoplab.chat.domain.model.constants.ChatConstants;
import com.shoplab.chat.domain.model.enums.MemoryOperation;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * What the chat does with the memory of a conversation: tell whether a request has one, read the part of it that goes
 * to the model, build the text the knowledge base is searched with, and store a finished turn. A failure of the memory
 * is counted and logged here with the request id and the operation, never with the texts or the conversation id.
 */
@Component
public class ConversationHistory {

    private static final Logger LOG = LoggerFactory.getLogger(ConversationHistory.class);

    private final ConversationMemoryPort memory;
    private final HistoryWindow window;
    private final FollowUpQuery followUp;
    private final MemoryProperties properties;
    private final ChatMetricsPort metrics;
    private final SmallTalk smallTalk;

    public ConversationHistory(ConversationMemoryPort memory, HistoryWindow window, FollowUpQuery followUp,
            MemoryProperties properties, ChatMetricsPort metrics, SmallTalk smallTalk) {
        this.memory = memory;
        this.window = window;
        this.followUp = followUp;
        this.properties = properties;
        this.metrics = metrics;
        this.smallTalk = smallTalk;
    }

    /**
     * The conversation of a request, empty when it has none or the memory is turned off. A malformed identifier is an
     * invalid request even when the memory is off, so a client finds its mistake in every environment.
     */
    public Optional<ConversationId> conversationOf(StreamChatCommand command) {
        return ConversationId.optional(command.conversationId()).filter(id -> properties.enabled());
    }

    /** The turns handed to the model; a conversation that has none yet is empty, a memory that fails is an error. */
    public Mono<HistorySelection> load(ConversationId id, String requestId) {
        return memory.recent(id, properties.maxTurns() + 1)
                .map(turns -> window.select(turns, properties.maxTurns(), properties.maxHistoryCharacters()))
                .doOnError(ConversationMemoryException.class, error -> failed(requestId, MemoryOperation.READ))
                .doOnNext(selection -> record(requestId, selection));
    }

    /**
     * The text for the search of context: the previous question of the conversation, if any, then the message. A turn
     * whose question was only a courtesy ("hola", "gracias") says nothing about the topic, so it is left out and
     * the search uses the last real question instead (LAB-114). The turn stays in the history the model receives.
     */
    public String searchText(String message, HistorySelection selection) {
        return searchText(message, selection, true);
    }

    /**
     * Like {@link #searchText(String, HistorySelection)}, but a turn that changed the intent of the conversation (a
     * policy question followed by a product search) does not carry the earlier questions: they would pull the new
     * search towards the old topic (specs/LAB-36).
     *
     * @param carryContext whether the earlier questions of the conversation go before the message
     */
    public String searchText(String message, HistorySelection selection, boolean carryContext) {
        if (!carryContext) {
            return message;
        }
        return followUp.compose(message, topicalTurns(selection), properties.effectiveRetrievalTurns(),
                ChatConstants.FOLLOW_UP_QUERY_MAX_CHARACTERS);
    }

    /** The last question of the conversation that was not a courtesy, when the history has one. */
    public Optional<String> lastTopicalQuestion(HistorySelection selection) {
        List<ConversationTurn> topical = topicalTurns(selection);
        return topical.isEmpty() ? Optional.empty() : Optional.of(topical.get(topical.size() - 1).question());
    }

    /**
     * Whether the message is a short question that only makes sense after the previous one ("¿y más baratas?",
     * "¿y en stock?"): the conversation has a topical turn, the message is brief and it opens as a continuation.
     */
    public boolean isShortFollowUp(String message, HistorySelection selection) {
        if (message == null || topicalTurns(selection).isEmpty()) {
            return false;
        }
        String[] words = message.strip().split("\\s+");
        if (words.length == 0 || words.length > ChatConstants.SHORT_FOLLOW_UP_MAX_WORDS) {
            return false;
        }
        String first = words[0].replaceAll("[^\\p{L}]", "").toLowerCase(Locale.ROOT);
        return ChatConstants.FOLLOW_UP_OPENERS.contains(first);
    }

    private List<ConversationTurn> topicalTurns(HistorySelection selection) {
        return selection.turns().stream()
                .filter(turn -> !smallTalk.isCourtesy(turn.question()))
                .toList();
    }

    /** Stores the finished turn and emits its public {@code turnId}; completes only once the turn is stored. */
    public Mono<String> save(ConversationId id, String requestId, String question, String answer,
            List<String> deliveredDocuments) {
        ConversationTurn turn = new ConversationTurn(
                question, answer, deliveredDocuments, ConversationTurn.traceIdOf(requestId));
        return memory.saveTurn(id, turn)
                .doOnError(ConversationMemoryException.class, error -> failed(requestId, MemoryOperation.WRITE));
    }

    private void failed(String requestId, MemoryOperation operation) {
        metrics.recordMemoryFailure(operation);
        LOG.warn("The conversation memory failed: requestId={}, operation={}", requestId, operation.tagValue());
    }

    private void record(String requestId, HistorySelection selection) {
        int characters = selection.turns().stream()
                .mapToInt(turn -> turn.question().length() + turn.answer().length()).sum();
        metrics.recordHistory(selection.turns().size() * 2, selection.trimmed());
        LOG.info("Conversation history: requestId={}, turns={}, characters={}, trimmed={}", requestId,
                selection.turns().size(), characters, selection.trimmed());
    }
}

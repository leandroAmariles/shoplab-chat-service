package com.shoplab.chat.application.usecase;

import static com.shoplab.chat.support.SmallTalkTestSupport.smallTalk;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.application.port.out.ChatModelPort;
import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.application.port.out.IntentClassifierPort;
import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.config.ChatProperties;
import com.shoplab.chat.config.IntentRoutingProperties;
import com.shoplab.chat.config.MemoryProperties;
import com.shoplab.chat.config.RagProperties;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.domain.model.StreamChatCommand;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.NoContextMode;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import com.shoplab.chat.infrastructure.out.intent.RuleBasedIntentClassifier;
import com.shoplab.chat.infrastructure.out.tracing.NoOpChatTrace;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * A classifier that judges the previous question in the same call (specs/LAB-121, research R2): the turn makes one
 * call, takes the previous intent from its answer and still cuts the context when the subject changes.
 */
class StreamChatIntentModelRoutingTests {

    private static final String ID = "3f1b6c52-8d0e-4c1a-9a53-7b2a0c9d4e11";
    private static final String PREVIOUS_QUESTION = "busco zapatillas por menos de 200";

    private final ChatMetricsPort metrics = mock(ChatMetricsPort.class);
    private final KnowledgeContextPort knowledge = mock(KnowledgeContextPort.class);
    private final ConversationMemoryPort memory = mock(ConversationMemoryPort.class);
    private final ChatModelPort model = mock(ChatModelPort.class);

    {
        when(knowledge.retrieve(any(), anyInt())).thenReturn(Mono.just(List.of()));
        when(knowledge.retrieve(any(), anyInt(), any(RetrievalFilterCriteria.class)))
                .thenReturn(Mono.just(List.of()));
        when(memory.recent(any(), anyInt()))
                .thenReturn(Mono.just(List.of(new ConversationTurn(PREVIOUS_QUESTION, "Estas zapatillas."))));
        when(memory.saveTurn(any(), any())).thenReturn(Mono.empty());
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("ok"));
    }

    /** A classifier of the model kind: it records every call and answers the same for any message. */
    private static final class ModelLikeClassifier implements IntentClassifierPort {

        final List<List<IntentClassificationRequest>> batches = new ArrayList<>();
        final List<IntentClassificationRequest> singles = new ArrayList<>();
        private final QueryIntent intent;
        private final QueryIntent previous;
        private final IntentFilterHints hints;

        ModelLikeClassifier(QueryIntent intent, QueryIntent previous, IntentFilterHints hints) {
            this.intent = intent;
            this.previous = previous;
            this.hints = hints;
        }

        @Override
        public Mono<IntentClassification> classify(IntentClassificationRequest request) {
            singles.add(request);
            return Mono.just(answer());
        }

        @Override
        public Mono<List<IntentClassification>> classifyAll(List<IntentClassificationRequest> requests) {
            batches.add(requests);
            return Mono.just(requests.stream().map(request -> answer()).toList());
        }

        @Override
        public boolean resolvesPreviousIntent() {
            return true;
        }

        private IntentClassification answer() {
            return new IntentClassification(intent, 0.9, "ml-service", IntentFallbackReason.NONE, hints, "3", null,
                    previous, null);
        }
    }

    private StreamChatUseCase useCase(IntentClassifierPort classifier) {
        IntentRoutingProperties routing = IntentRoutingProperties.defaults();
        SmallTalk courtesies = smallTalk(true, message -> Flux.just("Hola"));
        ConversationHistory history = new ConversationHistory(memory, new HistoryWindow(), new FollowUpQuery(),
                new MemoryProperties(null, null, null), metrics, courtesies);
        return new StreamChatUseCase(model, knowledge, new ContextSelector(), history, metrics,
                new ChatProperties(4000), new RagProperties(null, null, null, NoContextMode.MODEL, null),
                new NoOpChatTrace(), courtesies, classifier, new IntentFilterMapper(routing), routing);
    }

    private void run(StreamChatUseCase useCase, String message) {
        useCase.stream(new StreamChatCommand(message, "req-1", ID)).collectList().block();
    }

    /** The text of the one search the turn made, whether it carried a filter or searched the plain knowledge base. */
    private String searchedText() {
        List<String> searched = mockingDetails(knowledge).getInvocations().stream()
                .filter(invocation -> "retrieve".equals(invocation.getMethod().getName()))
                .map(invocation -> invocation.<String>getArgument(0))
                .toList();
        assertThat(searched).hasSize(1);
        return searched.get(0);
    }

    @Test
    void aTurnWithHistoryMakesOneBatchCallWithThePreviousQuestionAndNeverTheSingleCall() {
        ModelLikeClassifier classifier = new ModelLikeClassifier(QueryIntent.POLICY, null, IntentFilterHints.empty());

        run(useCase(classifier), "¿cuál es el plazo para devolver un producto?");

        assertThat(classifier.singles).isEmpty();
        assertThat(classifier.batches).hasSize(1);
        assertThat(classifier.batches.get(0)).singleElement().satisfies(request -> {
            assertThat(request.message()).isEqualTo("¿cuál es el plazo para devolver un producto?");
            assertThat(request.previousQuestion()).isEqualTo(PREVIOUS_QUESTION);
        });
    }

    @Test
    void aTurnWithoutHistoryHasNoPreviousQuestionToSend() {
        when(memory.recent(any(), anyInt())).thenReturn(Mono.just(List.of()));
        ModelLikeClassifier classifier = new ModelLikeClassifier(QueryIntent.POLICY, null, IntentFilterHints.empty());

        run(useCase(classifier), "¿cuál es el plazo para devolver un producto?");

        assertThat(classifier.batches).hasSize(1);
        assertThat(classifier.batches.get(0).get(0).previousQuestion()).isNull();
    }

    @Test
    void aChangeOfSubjectReportedByTheClassifierCutsTheEarlierQuestionsFromTheSearch() {
        ModelLikeClassifier classifier = new ModelLikeClassifier(
                QueryIntent.POLICY, QueryIntent.PRODUCT, IntentFilterHints.empty());

        run(useCase(classifier), "¿cuál es el plazo para devolver un producto?");

        assertThat(searchedText()).isEqualTo("¿cuál es el plazo para devolver un producto?");
    }

    @Test
    void theSameSubjectKeepsTheEarlierQuestionBeforeAShortFollowUp() {
        ModelLikeClassifier classifier = new ModelLikeClassifier(
                QueryIntent.PRODUCT, QueryIntent.PRODUCT, IntentFilterHints.empty());

        run(useCase(classifier), "¿y en stock?");

        assertThat(searchedText()).isEqualTo(PREVIOUS_QUESTION + "\n¿y en stock?");
    }

    @Test
    void anUnknownPreviousIntentCarriesTheContextAsBefore() {
        ModelLikeClassifier classifier = new ModelLikeClassifier(QueryIntent.PRODUCT, null, IntentFilterHints.empty());

        run(useCase(classifier), "¿y en stock?");

        assertThat(searchedText()).isEqualTo(PREVIOUS_QUESTION + "\n¿y en stock?");
    }

    @Test
    void theRulesClassifierKeepsTheCallsOfLab36() {
        IntentClassifierPort rules = new RuleBasedIntentClassifier() {
            int calls;

            @Override
            public Mono<IntentClassification> classify(IntentClassificationRequest request) {
                calls++;
                assertThat(request.previousQuestion()).isNull();
                return super.classify(request);
            }
        };

        run(useCase(rules), "¿y en stock?");

        assertThat(rules.resolvesPreviousIntent()).isFalse();
        assertThat(searchedText()).isEqualTo(PREVIOUS_QUESTION + "\n¿y en stock?");
    }
}

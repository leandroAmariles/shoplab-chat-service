package com.shoplab.chat.infrastructure.out.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.shoplab.chat.GatewayStubs;
import com.shoplab.chat.application.port.out.GenerationScope;
import com.shoplab.chat.application.port.out.PromptCatalogPort;
import com.shoplab.chat.application.port.out.TurnTrace;
import com.shoplab.chat.domain.exception.ChatModelException;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.PromptMessage;
import com.shoplab.chat.domain.model.PromptReference;
import com.shoplab.chat.domain.model.RetrievalTrace;
import com.shoplab.chat.domain.model.ServedModel;
import com.shoplab.chat.domain.model.TokenUsage;
import com.shoplab.chat.domain.model.ToolCallTrace;
import com.shoplab.chat.domain.model.constants.TracingConstants;
import com.shoplab.chat.domain.model.enums.PromptName;
import com.shoplab.chat.support.FixedPromptCatalog;
import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

/** The model adapter reports the generation to the trace of the turn it finds in the Reactor context (LAB-64). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class GatewayChatAdapterTraceTests extends ReactivePersistenceIntegrationTestBase {

    @RegisterExtension
    static WireMockExtension ollama = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort().gzipDisabled(true)).build();

    @DynamicPropertySource
    static void ollamaUrl(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.openai.base-url", () -> ollama.baseUrl() + "/v1");
    }

    @TestConfiguration
    static class Prompts {

        @Bean
        @Primary
        PromptCatalogPort testPrompts() {
            return FixedPromptCatalog.with(Map.of(
                    PromptName.CHAT_SYSTEM, "You are the test assistant"));
        }
    }

    @Autowired
    private GatewayChatAdapter adapter;

    private final RecordingTrace trace = new RecordingTrace();

    private Flux<String> answer(List<ConversationTurn> history, List<ContextFragment> context) {
        return adapter.streamAnswer("¿Plazo?", history, context)
                .contextWrite(reactorContext -> reactorContext.put(TracingConstants.TURN_TRACE_KEY, trace));
    }

    @Test
    void theTraceIsToldTheMainPromptFirstAndBeforeTheGenerationStarts() {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.body("Hola")));
        List<ContextFragment> context = List.of(new ContextFragment("returns.md", "Devoluciones", "", 0, "Texto.", 0.9));

        StepVerifier.create(answer(List.of(), context)).expectNext("Hola").verifyComplete();

        assertThat(trace.promptsTold).isEqualTo(1);
        assertThat(trace.startedWhenPromptsWereTold).as("told before the generation starts").isZero();
        assertThat(trace.prompts).extracting(prompt -> prompt.name())
                .containsExactly(PromptName.CHAT_SYSTEM, PromptName.CONTEXT);
        assertThat(trace.prompts.get(0).version()).isEqualTo(1);
        assertThat(trace.prompts.get(1).isDefault()).isTrue();
        assertThat(trace.overridden).isFalse();
    }

    @Test
    void withoutContextTheEmptyContextPromptIsTheOneReportedNextToTheSystemPrompt() {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.body("Hola")));

        StepVerifier.create(answer(List.of(), List.of())).expectNext("Hola").verifyComplete();

        assertThat(trace.prompts).extracting(prompt -> prompt.name())
                .containsExactly(PromptName.CHAT_SYSTEM, PromptName.EMPTY_CONTEXT);
    }

    @Test
    void aCourtesyReportsOnlyItsOwnPrompt() {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.body("Hola")));

        StepVerifier.create(adapter.streamReply("Hola")
                .contextWrite(reactorContext -> reactorContext.put(TracingConstants.TURN_TRACE_KEY, trace)))
                .expectNext("Hola").verifyComplete();

        assertThat(trace.prompts).extracting(prompt -> prompt.name()).containsExactly(PromptName.SMALL_TALK);
    }

    @Test
    void aTraceThatFailsToRecordThePromptsNeverBreaksTheAnswer() {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.body("Hola")));
        RecordingTrace broken = new RecordingTrace() {
            @Override
            public void promptsUsed(List<PromptReference> used, boolean overridden) {
                throw new IllegalStateException("the trace is broken");
            }
        };

        StepVerifier.create(adapter.streamAnswer("¿Plazo?", List.of(), List.of())
                .contextWrite(reactorContext -> reactorContext.put(TracingConstants.TURN_TRACE_KEY, broken)))
                .expectNext("Hola").verifyComplete();
    }

    @Test
    void theTraceIsToldWhichModelReallyAnsweredAndThatItIsNotAFallbackWhenItIsThePrimaryOne() {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.body("Hola")));

        StepVerifier.create(answer(List.of(), List.of())).expectNext("Hola").verifyComplete();

        assertThat(trace.completedServed).isEqualTo(new ServedModel("chat", false));
    }

    @Test
    void whenTheGatewayFellBackTheTraceSeesTheFallbackModelAndTheFallbackMark() {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(
                GatewayStubs.bodyServedBy(GatewayStubs.FALLBACK_MODEL, "Hola")));

        StepVerifier.create(answer(List.of(), List.of())).expectNext("Hola").verifyComplete();

        assertThat(trace.completedServed).isEqualTo(new ServedModel("chat-fallback", true));
    }

    @Test
    void theGenerationIsReportedWithTheModelTheParametersAndThePromptThatWasSent() {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.bodyWithUsage(11, 7, "Diez ", "días")));
        List<ContextFragment> context = List.of(new ContextFragment("returns.md", "Devoluciones", "Plazos", 0,
                "Treinta días.", 0.9));

        StepVerifier.create(answer(List.of(new ConversationTurn("Hola", "Buenas")), context))
                .expectNext("Diez ", "días").verifyComplete();

        assertThat(trace.started).isEqualTo(1);
        assertThat(trace.model).isEqualTo("chat");
        assertThat(trace.parameters).containsEntry("provider", "ollama");
        assertThat(trace.messages).extracting(PromptMessage::role)
                .containsExactly("system", "user", "assistant", "user");
        assertThat(trace.messages.get(0).content()).isEqualTo("You are the test assistant");
        assertThat(trace.messages.get(3).content()).contains("Treinta días.").contains("¿Plazo?");
        assertThat(trace.firstTokens).isEqualTo(1);
        assertThat(trace.completedUsage).isEqualTo(new TokenUsage(11, 7));
        assertThat(trace.completedAnswer).isEqualTo("Diez días");
    }

    @Test
    void whenTheModelDoesNotReportTokensTheUsageIsUnknownNotZero() {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.body("Hola")));

        StepVerifier.create(answer(List.of(), List.of())).expectNext("Hola").verifyComplete();

        assertThat(trace.completedUsage.isKnown()).isFalse();
        assertThat(trace.completedUsage.inputTokens()).isNull();
    }

    @Test
    void aFailureOfTheModelIsReportedAndStillReachesTheCaller() {
        ollama.stubFor(com.github.tomakehurst.wiremock.client.WireMock.post(
                com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo(GatewayStubs.CHAT_PATH))
                .willReturn(aResponse().withStatus(500)));

        StepVerifier.create(answer(List.of(), List.of())).expectError(ChatModelException.class).verify();

        assertThat(trace.failure).isInstanceOf(ChatModelException.class);
        assertThat(trace.completedUsage).isNull();
    }

    @Test
    void aCancelledAnswerReportsWhatHadArrived() {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.body("Diez ", "días")));

        StepVerifier.create(answer(List.of(), List.of()).take(1)).expectNext("Diez ").verifyComplete();

        assertThat(trace.cancelledAnswer).isEqualTo("Diez ");
        assertThat(trace.completedUsage).isNull();
    }

    @Test
    void withoutATraceInTheContextTheAnswerIsTheSame() {
        GatewayStubs.stubAnyChat(ollama, GatewayStubs.streaming(GatewayStubs.body("Hola")));

        StepVerifier.create(adapter.streamAnswer("¿Plazo?", List.of(), List.of())).expectNext("Hola")
                .verifyComplete();

        assertThat(trace.started).isZero();
    }

    /** Keeps what the adapter reports. */
    private static class RecordingTrace implements TurnTrace {

        private int started;
        private int firstTokens;
        private String model;
        private Map<String, Object> parameters;
        private List<PromptMessage> messages = new ArrayList<>();
        private TokenUsage completedUsage;
        private String completedAnswer;
        private ServedModel completedServed;
        private Throwable failure;
        private String cancelledAnswer;
        private List<PromptReference> prompts;
        private boolean overridden;
        private int promptsTold;
        private int startedWhenPromptsWereTold = -1;

        @Override
        public void promptsUsed(List<PromptReference> used, boolean overridden) {
            promptsTold++;
            startedWhenPromptsWereTold = started;
            this.prompts = used;
            this.overridden = overridden;
        }

        @Override
        public void historyTurns(int turns) {
            // not reported by the model adapter
        }

        @Override
        public void retrieval(RetrievalTrace retrieval, Duration elapsed) {
            // not reported by the model adapter
        }

        @Override
        public void fixedMessageAnswer() {
            // not reported by the model adapter
        }

        @Override
        public void smallTalkAnswer() {
            // not reported by the model adapter
        }

        @Override
        public GenerationScope startGeneration(String model, Map<String, Object> parameters,
                List<PromptMessage> messages) {
            started++;
            this.model = model;
            this.parameters = parameters;
            this.messages = messages;
            return new GenerationScope() {
                @Override
                public void firstToken() {
                    firstTokens++;
                }

                @Override
                public void complete(TokenUsage usage, String answer) {
                    completedUsage = usage;
                    completedAnswer = answer;
                }

                @Override
                public void complete(TokenUsage usage, String answer, ServedModel served) {
                    completedServed = served;
                    complete(usage, answer);
                }

                @Override
                public void fail(Throwable error) {
                    failure = error;
                }

                @Override
                public void cancel(String partialAnswer) {
                    cancelledAnswer = partialAnswer;
                }
            };
        }

        @Override
        public void toolCall(ToolCallTrace call, Duration elapsed) {
            // covered by TracedToolCallbackTests
        }
    }
}

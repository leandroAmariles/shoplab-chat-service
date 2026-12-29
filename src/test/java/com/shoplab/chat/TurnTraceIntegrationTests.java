package com.shoplab.chat;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static com.shoplab.chat.support.RecordedSpansConfig.SECRET_KEY;
import static com.shoplab.chat.support.RecordedSpansConfig.SPANS;
import static com.shoplab.chat.support.RecordedSpansConfig.attr;
import static com.shoplab.chat.support.RecordedSpansConfig.flush;
import static com.shoplab.chat.support.RecordedSpansConfig.span;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.shoplab.chat.application.port.out.ChatTracePort;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.infrastructure.out.tracing.DerivedTraceIdGenerator;
import com.shoplab.chat.support.SqlFixtures;
import com.shoplab.chat.support.RecordedSpansConfig;
import com.shoplab.chat.support.StubKnowledgeContext;
import com.shoplab.chat.support.StubKnowledgeContextConfig;
import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import io.opentelemetry.sdk.trace.data.SpanData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * One question through the whole chat leaves one trace with the prompt, the context with its scores, the tokens and
 * the cost, and nothing of it reaches the logs (specs/LAB-64, US2).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({RecordedSpansConfig.class, StubKnowledgeContextConfig.class})
@ExtendWith(OutputCaptureExtension.class)
class TurnTraceIntegrationTests extends ReactivePersistenceIntegrationTestBase {

    private static final String SOURCE = "trace-test-policy.md";
    private static final String QUESTION = "Plazos\\n\\nTreinta dias.";
    private static final String CONVERSATION = "7d1c5a0e-2b7e-4a52-9b3e-3f6f4a0c9d21";

    @RegisterExtension
    static WireMockExtension ollama = WireMockExtension.newInstance()
            .options(wireMockConfig().dynamicPort().gzipDisabled(true)).build();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.openai.base-url", () -> ollama.baseUrl() + "/v1");
        RecordedSpansConfig.enableTracing(registry);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private StubKnowledgeContext knowledge;

    @Autowired
    private SqlFixtures sql;

    @Autowired
    private ChatTracePort chatTrace;

    @BeforeEach
    void prepare() {
        SPANS.reset();
        ollama.resetAll();
        GatewayStubs.stubAnyChat(ollama,
                GatewayStubs.streaming(GatewayStubs.bodyWithUsage(11, 7, "Treinta ", "dias.")));
        knowledge.reset();
        knowledge.answers(new ContextFragment(SOURCE, "Politica", "Politica > Plazos", 0,
                "Plazos\n\nTreinta dias.", 1.0));
    }

    private ChatTestClient client() {
        return new ChatTestClient(port);
    }

    @Test
    void aQuestionWithContextLeavesOneCompleteTraceDerivedFromItsRequestId() {
        ChatTestClient.Result result = client().post("{\"message\":\"" + QUESTION + "\"}", "text/event-stream",
                "trace-req-1");
        flush(chatTrace);

        assertThat(result.text()).isEqualTo("Treinta dias.");
        assertThat(SPANS.getFinishedSpanItems()).extracting(SpanData::getName)
                .containsExactlyInAnyOrder("chat-turn", "retrieval", "generation");
        SpanData root = span("chat-turn");
        assertThat(root.getTraceId()).isEqualTo(DerivedTraceIdGenerator.traceIdOf("trace-req-1"));
        assertThat(attr(root, "langfuse.trace.metadata.request_id")).isEqualTo("trace-req-1");
        assertThat(attr(root, "langfuse.trace.metadata.result")).isEqualTo("completed");
        assertThat(attr(root, "langfuse.environment")).isEqualTo("test");
        assertThat(attr(root, "langfuse.observation.output")).isEqualTo("Treinta dias.");
    }

    @Test
    void theRetrievalShowsTheFragmentWithItsSourceAndScoreAndThePromptCarriesIt() {
        client().post("{\"message\":\"" + QUESTION + "\"}", "text/event-stream", "trace-req-2");
        flush(chatTrace);

        String fragments = attr(span("retrieval"), "langfuse.observation.output");
        assertThat(fragments).contains("\"source\":\"" + SOURCE + "\"", "\"title\":\"Politica\"",
                "\"score\":", "Treinta dias.");
        String prompt = attr(span("generation"), "langfuse.observation.input");
        assertThat(prompt).contains("\\\"role\\\"".replace("\\\"", "\"")).contains("Treinta dias.")
                .contains("CONTEXTO");
    }

    @Test
    void theGenerationHasTheTokensTheModelReportedAndNoCostForALocalModel() {
        client().post("{\"message\":\"" + QUESTION + "\"}", "text/event-stream", "trace-req-3");
        flush(chatTrace);

        SpanData generation = span("generation");
        assertThat(attr(generation, "langfuse.observation.model.name")).isEqualTo("chat");
        assertThat(attr(generation, "langfuse.observation.usage_details"))
                .isEqualTo("{\"input\":11,\"output\":7,\"total\":18}");
        assertThat(attr(generation, "langfuse.observation.cost_details"))
                .isEqualTo("{\"input\":0.0,\"output\":0.0,\"total\":0.0}");
        assertThat(attr(generation, "langfuse.observation.metadata.cost_status")).isEqualTo("priced");
    }

    @Test
    void twoQuestionsOfTheSameConversationShareTheSession() {
        String body = "{\"message\":\"" + QUESTION + "\",\"conversationId\":\"" + CONVERSATION + "\"}";
        client().post(body, "text/event-stream", "trace-req-4a");
        client().post(body, "text/event-stream", "trace-req-4b");
        flush(chatTrace);

        assertThat(SPANS.getFinishedSpanItems().stream()
                .filter(item -> item.getName().equals("chat-turn"))
                .map(item -> attr(item, "langfuse.session.id")).toList())
                .containsExactly(CONVERSATION, CONVERSATION);
        sql.update("DELETE FROM chat.conversation_turn WHERE conversation_id = $1::uuid", CONVERSATION);
    }

    @Test
    void neitherTheLogsNorTheSpansCarryTheKeysAndTheLogsDoNotCarryTheContent(CapturedOutput output) {
        client().post("{\"message\":\"" + QUESTION + "\"}", "text/event-stream", "trace-req-5");
        flush(chatTrace);

        assertThat(output.getAll()).doesNotContain(SECRET_KEY, "Treinta dias.");
        SPANS.getFinishedSpanItems().forEach(item -> item.getAttributes().forEach(
                (key, value) -> assertThat(String.valueOf(value)).doesNotContain(SECRET_KEY)));
    }
}

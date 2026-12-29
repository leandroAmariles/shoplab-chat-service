package com.shoplab.chat;

import static com.shoplab.chat.support.RecordedSpansConfig.SPANS;
import static com.shoplab.chat.support.RecordedSpansConfig.attr;
import static com.shoplab.chat.support.RecordedSpansConfig.flush;
import static com.shoplab.chat.support.RecordedSpansConfig.span;
import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.port.out.ChatTracePort;
import com.shoplab.chat.support.EmptyKnowledgeContextConfig;
import com.shoplab.chat.support.RecordedSpansConfig;
import com.shoplab.chat.shared.exception.ResponseCodeEnum;
import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import io.opentelemetry.api.trace.StatusCode;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Ollama sends two fragments and drops the connection: the trace keeps what was already answered and says the turn
 * failed while generating (specs/LAB-64, US5).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "shoplab.chat.rag.no-context-mode=model")
@Import({EmptyKnowledgeContextConfig.class, RecordedSpansConfig.class})
class TraceMidStreamFailureIntegrationTests extends ReactivePersistenceIntegrationTestBase {

    private static final RawGatewayServer OLLAMA = new RawGatewayServer(List.of(
            GatewayStubs.chunk("uno "),
            GatewayStubs.chunk("dos")),
            200);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.openai.base-url", OLLAMA::baseUrl);
        RecordedSpansConfig.enableTracing(registry);
    }

    @AfterAll
    static void stopOllama() throws IOException {
        OLLAMA.close();
    }

    @LocalServerPort
    private int port;

    @Autowired
    private ChatTracePort chatTrace;

    @BeforeEach
    void prepare() {
        SPANS.reset();
    }

    @Test
    void aFailureInTheMiddleKeepsThePartialAnswerAndNamesTheStreamErrorAtTheGenerationStage() {
        ChatTestClient.Result response = new ChatTestClient(port).post("{\"message\":\"¿Cuánto tarda un envío?\"}",
                "text/event-stream", "mid-stream-1");
        flush(chatTrace);

        assertThat(response.text()).isEqualTo("uno dos");
        var root = span("chat-turn");
        assertThat(attr(root, "langfuse.trace.metadata.result")).isEqualTo("error");
        assertThat(attr(root, "langfuse.trace.metadata.error_code"))
                .isEqualTo(ResponseCodeEnum.CHAT_STREAM_FAILED.getCode());
        assertThat(attr(root, "langfuse.trace.metadata.failed_stage")).isEqualTo("generation");
        assertThat(attr(root, "langfuse.observation.output")).isEqualTo("uno dos");
        assertThat(span("generation").getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(SPANS.getFinishedSpanItems().stream().filter(item -> item.getName().equals("chat-turn")).count())
                .isEqualTo(1);
    }
}

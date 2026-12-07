package com.shoplab.chat.infrastructure.out.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.shoplab.chat.config.GatewayProperties;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.QueryRewriteRequest;
import com.shoplab.chat.infrastructure.out.gateway.GatewayQueryRewriterAdapter.InvalidRewriteOutputException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class GatewayQueryRewriterAdapterTest {

    @Mock
    private ChatModel chatModel;

    private GatewayQueryRewriterAdapter adapter;

    @BeforeEach
    void setUp() {
        adapter = new GatewayQueryRewriterAdapter(
                chatModel,
                new GatewayProperties("chat", Duration.ofSeconds(10), null));
    }

    @Test
    void parsesValidJsonStreamFromChatModel() {
        ChatResponse part1 = new ChatResponse(List.of(new Generation(new AssistantMessage(
                "{\"standaloneQuery\":\"¿Cuál es el plazo de envío internacional?\","))));
        ChatResponse part2 = new ChatResponse(List.of(new Generation(new AssistantMessage(
                "\"variants\":[\"tiempo entrega internacional\",\"envío al exterior plazos\"]}"))));
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(part1, part2));

        QueryRewriteRequest request = new QueryRewriteRequest(
                "¿y si es internacional?",
                List.of(new ConversationTurn("¿Cuánto tarda el envío?", "Tarda 3 a 5 días.")),
                true, true, 2);

        StepVerifier.create(adapter.rewrite(request))
                .assertNext(result -> {
                    assertThat(result.standaloneQuery()).isEqualTo("¿Cuál es el plazo de envío internacional?");
                    assertThat(result.variants())
                            .containsExactly("tiempo entrega internacional", "envío al exterior plazos");
                })
                .verifyComplete();
    }

    @Test
    void stripsMarkdownCodeFenceBeforeParsing() {
        ChatResponse response = new ChatResponse(List.of(new Generation(new AssistantMessage(
                "```json\n{\"standaloneQuery\":\"plazo devolución\",\"variants\":[\"devolver producto\"]}\n```"))));
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(response));

        QueryRewriteRequest request = new QueryRewriteRequest("¿plazo?", List.of(), false, true, 2);

        StepVerifier.create(adapter.rewrite(request))
                .assertNext(result -> {
                    assertThat(result.standaloneQuery()).isEqualTo("plazo devolución");
                    assertThat(result.variants()).containsExactly("devolver producto");
                })
                .verifyComplete();
    }

    @Test
    void failsWithInvalidRewriteOutputExceptionWhenJsonIsMalformed() {
        ChatResponse response = new ChatResponse(List.of(new Generation(new AssistantMessage("not json at all"))));
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(response));

        QueryRewriteRequest request = new QueryRewriteRequest("¿plazo?", List.of(), false, true, 2);

        StepVerifier.create(adapter.rewrite(request))
                .expectError(InvalidRewriteOutputException.class)
                .verify();
    }
}

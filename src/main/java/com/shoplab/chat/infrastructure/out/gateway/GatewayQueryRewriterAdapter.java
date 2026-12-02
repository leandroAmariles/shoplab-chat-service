package com.shoplab.chat.infrastructure.out.gateway;

import com.shoplab.chat.application.port.out.QueryRewriterPort;
import com.shoplab.chat.application.usecase.PromptRenderer;
import com.shoplab.chat.config.GatewayProperties;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.QueryRewriteRequest;
import com.shoplab.chat.domain.model.RewrittenQueryResult;
import com.shoplab.chat.domain.model.constants.GatewayConstants;
import com.shoplab.chat.shared.constants.GatewayHeaders;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Non-blocking {@link QueryRewriterPort} backed by the LiteLLM gateway via Spring AI {@link ChatModel} (specs/LAB-37).
 * Uses {@code chatModel.stream(prompt)} collected into a {@link Mono} so Netty event-loop threads never block.
 */
@Component
public class GatewayQueryRewriterAdapter implements QueryRewriterPort {

    private static final String PROMPT_RESOURCE = "prompts/chat-query-rewrite.txt";
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private final ChatModel chatModel;
    private final String primaryModel;
    private final String promptTemplate;

    @Autowired
    public GatewayQueryRewriterAdapter(ChatModel chatModel, GatewayProperties gateway) {
        this(chatModel, gateway, loadDefaultTemplate());
    }

    GatewayQueryRewriterAdapter(ChatModel chatModel, GatewayProperties gateway, String promptTemplate) {
        this.chatModel = chatModel;
        this.primaryModel = gateway.primaryModel();
        this.promptTemplate = promptTemplate;
    }

    @Override
    public Mono<RewrittenQueryResult> rewrite(QueryRewriteRequest request) {
        return Mono.deferContextual(reactorContext -> {
            String conversationId = reactorContext.getOrDefault(GatewayConstants.CONVERSATION_ID_CONTEXT_KEY, null);
            String requestId = reactorContext.getOrDefault(GatewayHeaders.REQUEST_ID_CONTEXT_KEY, null);
            String rendered = PromptRenderer.render(promptTemplate, Map.of(
                    "question", request.message(),
                    "history", formatHistory(request.recentTurns()),
                    "max_variants", String.valueOf(request.maxVariants()),
                    "rewrite_enabled", String.valueOf(request.rewriteWithHistory()),
                    "multi_query_enabled", String.valueOf(request.expandMultiQuery())));
            Prompt prompt = buildPrompt(List.of(new UserMessage(rendered)), conversationId, requestId);
            return chatModel.stream(prompt)
                    .mapNotNull(response -> response.getResult() == null ? null
                            : response.getResult().getOutput().getText())
                    .collect(Collectors.joining())
                    .map(GatewayQueryRewriterAdapter::parseResult);
        });
    }

    private Prompt buildPrompt(List<Message> messages, String conversationId, String requestId) {
        OpenAiChatOptions.Builder builder = OpenAiChatOptions.builder().model(primaryModel);
        if (conversationId != null) {
            builder.user(conversationId);
        }
        if (requestId != null) {
            builder.customHeaders(Map.of(GatewayHeaders.REQUEST_ID_HEADER, requestId));
        }
        return new Prompt(messages, builder.build());
    }

    private static String loadDefaultTemplate() {
        ClassPathResource resource = new ClassPathResource(PROMPT_RESOURCE);
        try (InputStream stream = resource.getInputStream()) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("Cannot read default query rewrite prompt: " + PROMPT_RESOURCE, ex);
        }
    }

    private static String formatHistory(List<ConversationTurn> turns) {
        if (turns == null || turns.isEmpty()) {
            return "(sin historial previo)";
        }
        StringBuilder sb = new StringBuilder();
        for (ConversationTurn turn : turns) {
            if (!sb.isEmpty()) {
                sb.append('\n');
            }
            sb.append("Usuario: ").append(turn.question()).append('\n');
            sb.append("Asistente: ").append(turn.answer());
        }
        return sb.toString();
    }

    static RewrittenQueryResult parseResult(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new InvalidRewriteOutputException("Empty query rewrite response");
        }
        String cleaned = stripCodeFence(raw.trim());
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        if (start < 0 || end < start) {
            throw new InvalidRewriteOutputException("No JSON object in query rewrite response");
        }
        String json = cleaned.substring(start, end + 1);
        try {
            JsonNode root = MAPPER.readTree(json);
            String standalone = root.path("standaloneQuery").asString("");
            java.util.ArrayList<String> variants = new java.util.ArrayList<>();
            JsonNode variantsNode = root.path("variants");
            if (variantsNode.isArray()) {
                for (JsonNode item : variantsNode) {
                    String text = item.asString("");
                    if (!text.isBlank()) {
                        variants.add(text);
                    }
                }
            }
            return new RewrittenQueryResult(standalone, variants);
        } catch (RuntimeException ex) {
            throw new InvalidRewriteOutputException("Malformed JSON in query rewrite response", ex);
        }
    }

    private static String stripCodeFence(String text) {
        if (!text.startsWith("```")) {
            return text;
        }
        int firstNewline = text.indexOf('\n');
        if (firstNewline < 0) {
            return text;
        }
        String withoutOpening = text.substring(firstNewline + 1);
        int closing = withoutOpening.lastIndexOf("```");
        return closing >= 0 ? withoutOpening.substring(0, closing).trim() : withoutOpening.trim();
    }

    /** Signals that the model returned text that cannot be parsed into a {@link RewrittenQueryResult}. */
    public static final class InvalidRewriteOutputException extends RuntimeException {
        public InvalidRewriteOutputException(String message) {
            super(message);
        }

        public InvalidRewriteOutputException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}

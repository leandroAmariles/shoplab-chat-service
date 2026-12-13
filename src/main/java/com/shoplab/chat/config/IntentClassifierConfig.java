package com.shoplab.chat.config;

import java.time.Duration;
import com.shoplab.chat.application.port.out.IntentClassifierPort;
import com.shoplab.chat.application.usecase.IntentPreviewRouter;
import com.shoplab.chat.domain.model.enums.ClassifierProvider;
import com.shoplab.chat.infrastructure.out.intent.HttpIntentClassifierClient;
import com.shoplab.chat.infrastructure.out.intent.IntentHintExtractor;
import com.shoplab.chat.infrastructure.out.intent.LlmIntentClassifier;
import com.shoplab.chat.infrastructure.out.intent.RuleBasedIntentClassifier;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * The classifier that decides the intent of a turn, chosen by {@code shoplab.chat.intent-routing.classifier}: the rules
 * of LAB-36 (default) or the model served by {@code ml-service}, over a {@code WebClient} that forwards the request id
 * and trace (specs/LAB-121, research R6 and R7). The rules need no network client.
 */
@Configuration
public class IntentClassifierConfig {

    private static final Duration PREVIEW_TIMEOUT = Duration.ofSeconds(30);

    @Bean
    public IntentHintExtractor intentHintExtractor() {
        return new IntentHintExtractor();
    }

    @Bean
    public IntentClassifierPort intentClassifierPort(IntentRoutingProperties routing,
            ObjectProvider<WebClient.Builder> builders, IntentHintExtractor hintExtractor) {
        if (routing.classifier() != ClassifierProvider.MODEL) {
            return new RuleBasedIntentClassifier();
        }
        return new HttpIntentClassifierClient(modelClient(routing, builders), hintExtractor,
                routing.effectiveConfidenceThreshold());
    }

    /**
     * The router of the retrieval preview, with the three classifiers it compares (specs/LAB-121, US5). It exists only
     * where the preview does, so the language-model classifier is never part of a production turn.
     */
    @Bean
    @ConditionalOnProperty(name = "shoplab.chat.query-rewrite.preview-enabled", havingValue = "true")
    public IntentPreviewRouter intentPreviewRouter(IntentRoutingProperties routing,
            ObjectProvider<WebClient.Builder> builders, IntentHintExtractor hintExtractor, ChatModel chatModel,
            RagProperties rag) {
        // The preview has no turn to protect: it waits for a slow model so that its latency can be measured.
        IntentClassifierPort model = routing.modelBaseUrl() == null ? null
                : new HttpIntentClassifierClient(modelClient(routing, builders),
                        hintExtractor, modelThreshold(routing));
        LlmIntentClassifier llm = new LlmIntentClassifier(chatModel, routing.llmModel(), hintExtractor);
        return new IntentPreviewRouter(new RuleBasedIntentClassifier(), model, llm, routing, PREVIEW_TIMEOUT,
                rag.similarityThreshold());
    }

    private static double modelThreshold(IntentRoutingProperties routing) {
        return routing.modelConfidenceThreshold() != null ? routing.modelConfidenceThreshold()
                : routing.confidenceThreshold();
    }

    private static WebClient modelClient(IntentRoutingProperties routing, ObjectProvider<WebClient.Builder> builders) {
        return builders.getIfAvailable(WebClient::builder).clone()
                .baseUrl(routing.modelBaseUrl())
                .filter(RetrievalClientConfig.propagateRequest())
                .build();
    }
}

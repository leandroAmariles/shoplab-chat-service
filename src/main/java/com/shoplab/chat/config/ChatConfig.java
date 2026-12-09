package com.shoplab.chat.config;

import com.shoplab.chat.api.AssistantSettingsApi;
import com.shoplab.chat.application.port.in.GetAssistantSettingsServicePort;
import com.shoplab.chat.application.port.out.IntentClassifierPort;
import com.shoplab.chat.application.usecase.GetAssistantSettingsUseCase;
import com.shoplab.chat.application.usecase.IntentFilterMapper;
import com.shoplab.chat.infrastructure.out.intent.RuleBasedIntentClassifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({ChatProperties.class, RagProperties.class, MemoryProperties.class,
        GatewayProperties.class, SmallTalkProperties.class, FeedbackProperties.class, IntentRoutingProperties.class,
        QueryRewriteProperties.class, RerankProperties.class})
public class ChatConfig {

    @Bean
    @ConditionalOnBean(AssistantSettingsApi.class)
    public GetAssistantSettingsServicePort getAssistantSettingsServicePort(AssistantSettingsApi assistantSettingsApi) {
        return new GetAssistantSettingsUseCase(assistantSettingsApi);
    }

    @Bean
    public IntentClassifierPort intentClassifierPort() {
        return new RuleBasedIntentClassifier();
    }

    @Bean
    public IntentFilterMapper intentFilterMapper(IntentRoutingProperties intentRoutingProperties) {
        return new IntentFilterMapper(intentRoutingProperties);
    }
}

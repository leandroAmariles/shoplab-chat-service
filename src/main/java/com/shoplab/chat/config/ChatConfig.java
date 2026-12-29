package com.shoplab.chat.config;

import com.shoplab.chat.api.AssistantSettingsApi;
import com.shoplab.chat.application.port.in.GetAssistantSettingsServicePort;
import com.shoplab.chat.application.usecase.GetAssistantSettingsUseCase;
import com.shoplab.chat.application.usecase.IntentFilterMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration
@EnableConfigurationProperties({ChatProperties.class, RagProperties.class, MemoryProperties.class,
        GatewayProperties.class, SmallTalkProperties.class, FeedbackProperties.class, IntentRoutingProperties.class,
        QueryRewriteProperties.class, RerankProperties.class, PersistenceProperties.class})
public class ChatConfig {

    private static final Logger LOG = LoggerFactory.getLogger(ChatConfig.class);

    /**
     * Rejects an invalid {@code shoplab.persistence.mode} before any bean exists. Left to the properties bean alone, the
     * start would fail first on a use case that finds no persistence adapter, and the message would not name the
     * property. Binding runs the validation of {@link PersistenceProperties}, the one place that knows the valid values.
     */
    @Bean
    static BeanFactoryPostProcessor persistenceModeValidator(Environment environment) {
        return beanFactory -> Binder.get(environment).bindOrCreate("shoplab.persistence", PersistenceProperties.class);
    }

    /** Writes the persistence mode once the application is up, so an operator sees which adapters are serving. */
    @Bean
    ApplicationRunner persistenceModeLogger(PersistenceProperties persistence) {
        return arguments -> LOG.info("Persistence mode: {}", persistence.mode());
    }

    @Bean
    @ConditionalOnBean(AssistantSettingsApi.class)
    public GetAssistantSettingsServicePort getAssistantSettingsServicePort(AssistantSettingsApi assistantSettingsApi) {
        return new GetAssistantSettingsUseCase(assistantSettingsApi);
    }

    @Bean
    public IntentFilterMapper intentFilterMapper(IntentRoutingProperties intentRoutingProperties) {
        return new IntentFilterMapper(intentRoutingProperties);
    }
}

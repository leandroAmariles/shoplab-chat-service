package com.shoplab.chat.support;

import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import java.util.List;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import reactor.core.publisher.Mono;

/**
 * For the chat tests that predate the retrieval-augmented answers (LAB-12): the knowledge base knows nothing, so the
 * only Ollama endpoint they have to simulate is the chat one.
 */
@TestConfiguration
public class EmptyKnowledgeContextConfig {

    @Bean
    @Primary
    KnowledgeContextPort emptyKnowledgeContext() {
        return new KnowledgeContextPort() {
            @Override
            public Mono<List<ContextFragment>> retrieve(String question, int limit) {
                return Mono.just(List.of());
            }

            @Override
            public Mono<List<ContextFragment>> retrieve(String question, int limit,
                    RetrievalFilterCriteria filters) {
                return Mono.just(List.of());
            }
        };
    }
}

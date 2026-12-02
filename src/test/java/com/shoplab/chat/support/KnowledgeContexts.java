package com.shoplab.chat.support;

import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import java.util.List;
import java.util.function.BiFunction;
import reactor.core.publisher.Mono;

/** Test doubles of the search of context that answer the same whatever filters the intent of the question adds. */
public final class KnowledgeContexts {

    private KnowledgeContexts() {
    }

    /**
     * A search that answers the question the same with or without metadata filters (specs/LAB-36): the tests that use
     * it are about the flow of the chat, and the filters are checked where they are applied.
     */
    public static KnowledgeContextPort answering(BiFunction<String, Integer, Mono<List<ContextFragment>>> search) {
        return new KnowledgeContextPort() {
            @Override
            public Mono<List<ContextFragment>> retrieve(String question, int limit) {
                return search.apply(question, limit);
            }

            @Override
            public Mono<List<ContextFragment>> retrieve(String question, int limit,
                    RetrievalFilterCriteria filters) {
                return search.apply(question, limit);
            }
        };
    }
}

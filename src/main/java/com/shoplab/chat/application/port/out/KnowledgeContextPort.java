package com.shoplab.chat.application.port.out;

import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import java.util.List;
import reactor.core.publisher.Mono;

public interface KnowledgeContextPort {

    /**
     * Candidate fragments for the question, closest first; empty when nothing qualifies. Any failure is a
     * {@code KnowledgeRetrievalException}.
     */
    Mono<List<ContextFragment>> retrieve(String question, int limit);

    /**
     * The same search narrowed by the metadata filters of the intent of the question (specs/LAB-36). A criteria without
     * secondary filters on the knowledge base is the plain search above, so the behavior of before LAB-36 is kept.
     * An adapter that cannot send filters must not ignore them silently.
     */
    default Mono<List<ContextFragment>> retrieve(String question, int limit, RetrievalFilterCriteria filters) {
        if (filters == null || filters.isDefaultKnowledge()) {
            return retrieve(question, limit);
        }
        return Mono.error(new UnsupportedOperationException("This adapter does not support metadata filters"));
    }
}

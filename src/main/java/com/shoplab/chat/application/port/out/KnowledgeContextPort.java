package com.shoplab.chat.application.port.out;

import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import com.shoplab.chat.domain.model.RetrievedContext;
import com.shoplab.chat.domain.model.enums.SearchMode;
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

    /**
     * The search with the strategy to use and how it was answered (specs/LAB-35). The default is the vector search of
     * {@link #retrieve(String, int, RetrievalFilterCriteria)}, so adapters and test doubles that only know that one keep
     * working; the HTTP adapter overrides it to ask for the hybrid search.
     */
    default Mono<RetrievedContext> retrieveContext(String question, int limit, RetrievalFilterCriteria filters,
            SearchMode mode) {
        return retrieve(question, limit, filters).map(RetrievedContext::vector);
    }
}

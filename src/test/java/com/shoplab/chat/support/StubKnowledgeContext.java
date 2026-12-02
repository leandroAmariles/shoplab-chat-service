package com.shoplab.chat.support;

import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.domain.exception.KnowledgeRetrievalException;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RetrievalFilterCriteria;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import reactor.core.publisher.Mono;

/**
 * Stands for retrieval-service in the tests of the whole chat (LAB-129): each test says what the search answers. The
 * search itself is tested in shoplab-retrieval-service, and the client that calls it in HttpKnowledgeSearchClientTests.
 */
public class StubKnowledgeContext implements KnowledgeContextPort {

    private final List<String> questions = new CopyOnWriteArrayList<>();
    private final List<RetrievalFilterCriteria> filters = new CopyOnWriteArrayList<>();
    private volatile Function<String, List<ContextFragment>> search = question -> List.of();
    private volatile boolean failing;

    @Override
    public Mono<List<ContextFragment>> retrieve(String question, int limit) {
        return Mono.defer(() -> {
            questions.add(question);
            if (failing) {
                return Mono.error(new KnowledgeRetrievalException(new IllegalStateException("simulated")));
            }
            return Mono.just(search.apply(question).stream().limit(limit).toList());
        });
    }

    /**
     * The search narrowed by the intent of the question (specs/LAB-36). The stub answers as for the plain question,
     * since the filters are checked where they are applied; it only remembers them.
     */
    @Override
    public Mono<List<ContextFragment>> retrieve(String question, int limit, RetrievalFilterCriteria criteria) {
        filters.add(criteria);
        return retrieve(question, limit);
    }

    public List<RetrievalFilterCriteria> filters() {
        return List.copyOf(filters);
    }

    public void answers(ContextFragment... fragments) {
        List<ContextFragment> all = List.of(fragments);
        this.search = question -> all;
    }

    public void answersWhen(Function<String, List<ContextFragment>> behaviour) {
        this.search = behaviour;
    }

    public void fails() {
        this.failing = true;
    }

    public void reset() {
        this.search = question -> List.of();
        this.failing = false;
        questions.clear();
        filters.clear();
    }

    public List<String> questions() {
        return List.copyOf(questions);
    }
}

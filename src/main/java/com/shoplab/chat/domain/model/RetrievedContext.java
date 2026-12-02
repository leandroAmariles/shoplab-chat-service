package com.shoplab.chat.domain.model;

import com.shoplab.chat.domain.model.enums.SearchMode;
import java.util.List;

/**
 * What a knowledge search returned: the fragments and how they were found (specs/LAB-35). In {@code VECTOR} mode the
 * candidate counts are zero and {@code degraded} is false.
 *
 * @param fragments        fragments in the order the search ranked them
 * @param mode             strategy that produced them
 * @param degraded         one of the two branches of a hybrid search was unavailable
 * @param vectorCandidates candidates of the vector branch before fusion
 * @param lexicalCandidates candidates of the full-text branch before fusion
 */
public record RetrievedContext(List<ContextFragment> fragments, SearchMode mode, boolean degraded,
        int vectorCandidates, int lexicalCandidates) {

    public RetrievedContext {
        fragments = fragments == null ? List.of() : List.copyOf(fragments);
        mode = mode == null ? SearchMode.VECTOR : mode;
    }

    /** The result of a plain vector search. */
    public static RetrievedContext vector(List<ContextFragment> fragments) {
        return new RetrievedContext(fragments, SearchMode.VECTOR, false, 0, 0);
    }
}

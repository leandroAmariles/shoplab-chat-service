package com.shoplab.chat.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RetrievedContext;
import com.shoplab.chat.domain.model.enums.SearchMode;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The threshold alone, which the reranking needs before it reorders (specs/LAB-38). */
class ContextSelectorQualifyTests {

    private final ContextSelector selector = new ContextSelector();

    private static ContextFragment fragment(int position, double score) {
        return new ContextFragment("doc.md", "Doc", "", position, "texto largo " + position, score);
    }

    @Test
    void keepsTheFragmentsAtOrAboveTheThresholdInTheOrderOfTheSearch() {
        RetrievedContext context = RetrievedContext.vector(List.of(fragment(0, 0.9), fragment(1, 0.5),
                fragment(2, 0.6), fragment(3, 0.59)));

        assertThat(selector.qualify(context, 0.6)).extracting(ContextFragment::position).containsExactly(0, 2);
    }

    @Test
    void aThresholdOfZeroKeepsEverything() {
        RetrievedContext context = RetrievedContext.vector(List.of(fragment(0, 0.1), fragment(1, 0.0)));

        assertThat(selector.qualify(context, 0.0)).hasSize(2);
    }

    @Test
    void aDegradedHybridSearchHasNoSimilarityToCompareSoItIsNotApplied() {
        RetrievedContext degraded = new RetrievedContext(List.of(fragment(0, 0.0), fragment(1, 0.0)),
                SearchMode.HYBRID, true, 0, 2);

        assertThat(selector.qualify(degraded, 0.6)).hasSize(2);
    }

    @Test
    void selectingAfterQualifyingGivesTheSameFragmentsAsSelectingDirectly() {
        RetrievedContext context = RetrievedContext.vector(List.of(fragment(0, 0.9), fragment(1, 0.5),
                fragment(2, 0.7)));

        List<ContextFragment> direct = selector.select(context, 0.6, 8000);
        List<ContextFragment> split = selector.select(selector.qualify(context, 0.6), 0, 8000);

        assertThat(split).isEqualTo(direct);
    }
}

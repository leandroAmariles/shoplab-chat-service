package com.shoplab.chat.domain.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.service.QueryFusion.FusionOutcome;
import java.util.List;
import org.junit.jupiter.api.Test;

class QueryFusionTest {

    @Test
    void deduplicatesBySourceAndPositionAndRanksSharedHitsHigher() {
        ContextFragment a1 = fragment("doc-a.md", 1, 0.72);
        ContextFragment b0 = fragment("doc-b.md", 0, 0.85);
        ContextFragment a1Higher = fragment("doc-a.md", 1, 0.81);
        ContextFragment c2 = fragment("doc-c.md", 2, 0.79);

        FusionOutcome outcome = QueryFusion.fuse(
                List.of(List.of(b0, a1), List.of(a1Higher, c2)),
                60,
                5);

        assertThat(outcome.totalCandidatesBeforeDedup()).isEqualTo(4);
        assertThat(outcome.fragments()).hasSize(3);
        // doc-a.md#1 appears in both lists (rank 2 + rank 1) so it ranks first with highest individual score 0.81
        assertThat(outcome.fragments().get(0).source()).isEqualTo("doc-a.md");
        assertThat(outcome.fragments().get(0).position()).isEqualTo(1);
        assertThat(outcome.fragments().get(0).score()).isEqualTo(0.81);
        // doc-b.md#0 and doc-c.md#2 both have rank 1 in one list; doc-b.md#0 comes first by key tie-breaker
        assertThat(outcome.fragments().get(1).source()).isEqualTo("doc-b.md");
        assertThat(outcome.fragments().get(2).source()).isEqualTo("doc-c.md");
    }

    @Test
    void truncatesToLimitAndHandlesEmptyInputs() {
        ContextFragment a0 = fragment("doc-a.md", 0, 0.9);
        ContextFragment b0 = fragment("doc-b.md", 0, 0.8);

        FusionOutcome limited = QueryFusion.fuse(List.of(List.of(a0, b0)), 60, 1);
        assertThat(limited.fragments()).containsExactly(a0);

        FusionOutcome empty = QueryFusion.fuse(List.of(), 60, 5);
        assertThat(empty.fragments()).isEmpty();
        assertThat(empty.totalCandidatesBeforeDedup()).isZero();
    }

    private static ContextFragment fragment(String source, int position, double score) {
        return new ContextFragment(source, "Title", "Section", position, "Text " + source + "#" + position, score);
    }
}

package com.shoplab.chat.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RetrievedContext;
import com.shoplab.chat.domain.model.enums.SearchMode;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What the selector does with a hybrid context that lost its embedding (specs/LAB-35, research D-8). */
class ContextSelectorDegradedTests {

    private static final int BUDGET = 1000;
    private static final double THRESHOLD = 0.60;

    private final ContextSelector selector = new ContextSelector();

    private static ContextFragment fragment(String text, double score) {
        return new ContextFragment("policy.md", "Title", "Section", 0, text, score);
    }

    private static RetrievedContext hybrid(boolean degraded, ContextFragment... fragments) {
        return new RetrievedContext(List.of(fragments), SearchMode.HYBRID, degraded, 0, fragments.length);
    }

    @Test
    void aDegradedContextKeepsEveryFragmentTheSearchReturnedWithoutApplyingTheThreshold() {
        RetrievedContext context = hybrid(true, fragment("first", 0.0), fragment("second", 0.0),
                fragment("third", 0.0));

        assertThat(selector.select(context, THRESHOLD, BUDGET)).extracting(ContextFragment::text)
                .containsExactly("first", "second", "third");
    }

    @Test
    void aCompleteHybridContextStillAppliesTheThresholdToTheCosine() {
        RetrievedContext context = hybrid(false, fragment("close", 0.72), fragment("far", 0.31),
                fragment("textual", 0.0));

        assertThat(selector.select(context, THRESHOLD, BUDGET)).extracting(ContextFragment::text)
                .containsExactly("close");
    }

    @Test
    void aVectorContextBehavesExactlyLikeTheListOfFragments() {
        List<ContextFragment> fragments = List.of(fragment("close", 0.72), fragment("far", 0.31));

        assertThat(selector.select(RetrievedContext.vector(fragments), THRESHOLD, BUDGET))
                .isEqualTo(selector.select(fragments, THRESHOLD, BUDGET));
    }

    @Test
    void aDegradedContextStillRespectsTheCharacterBudgetAndRepeatedText() {
        RetrievedContext context = hybrid(true, fragment("same text", 0.0), fragment("Same  Text", 0.0),
                fragment("x".repeat(30), 0.0), fragment("y".repeat(30), 0.0));

        assertThat(selector.select(context, THRESHOLD, 40)).extracting(ContextFragment::text)
                .containsExactly("same text", "x".repeat(30));
    }

    @Test
    void aDegradedContextWithoutFragmentsIsAnEmptyContext() {
        assertThat(selector.select(hybrid(true), THRESHOLD, BUDGET)).isEmpty();
    }
}

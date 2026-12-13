package com.shoplab.chat.application.port.out;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** What a classifier that only knows one message at a time gets for free (specs/LAB-121, research R2). */
class IntentClassifierPortDefaultsTests {

    private final List<String> asked = new ArrayList<>();

    private final IntentClassifierPort oneByOne = request -> {
        asked.add(request.message());
        if ("boom".equals(request.message())) {
            return Mono.error(new IllegalStateException("boom"));
        }
        return Mono.just(new IntentClassification(QueryIntent.PRODUCT, 0.9, "double", IntentFallbackReason.NONE,
                IntentFilterHints.empty()));
    };

    private static IntentClassificationRequest request(String message) {
        return new IntentClassificationRequest(message, null, false);
    }

    @Test
    void classifiesOneByOneAndKeepsTheOrder() {
        StepVerifier.create(oneByOne.classifyAll(List.of(request("a"), request("b"), request("c"))))
                .assertNext(results -> assertThat(results).hasSize(3))
                .verifyComplete();

        assertThat(asked).containsExactly("a", "b", "c");
    }

    @Test
    void anEmptyListIsAnEmptyList() {
        StepVerifier.create(oneByOne.classifyAll(List.of()))
                .assertNext(results -> assertThat(results).isEmpty())
                .verifyComplete();
    }

    @Test
    void oneFailureFailsTheWholeCall() {
        StepVerifier.create(oneByOne.classifyAll(List.of(request("a"), request("boom"), request("c"))))
                .expectError(IllegalStateException.class)
                .verify();

        assertThat(asked).containsExactly("a", "boom");
    }

    @Test
    void aClassifierDoesNotResolveThePreviousIntentUnlessItSaysSo() {
        assertThat(oneByOne.resolvesPreviousIntent()).isFalse();
    }
}

package com.shoplab.chat.application.port.out;

import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import java.util.List;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Outbound port for classifying customer queries into retrieval intents (POLICY, PRODUCT, ORDER) and extracting
 * optional structured metadata filter hints (specs/LAB-36; swapped for the model of {@code ml-service} in LAB-121).
 */
public interface IntentClassifierPort {

    Mono<IntentClassification> classify(IntentClassificationRequest request);

    /**
     * Classifies several requests in one go, in order. A classifier that costs a network call overrides it to make one
     * call for all of them (specs/LAB-121, research R2); the default classifies one by one. Any failure fails them all.
     */
    default Mono<List<IntentClassification>> classifyAll(List<IntentClassificationRequest> requests) {
        return Flux.fromIterable(requests).concatMap(this::classify).collectList();
    }

    /**
     * Whether {@link #classify} also judges {@link IntentClassificationRequest#previousQuestion()} and returns its
     * intent in {@link IntentClassification#previousIntent()}. When it does not, the caller classifies the previous
     * question itself, as before LAB-121.
     */
    default boolean resolvesPreviousIntent() {
        return false;
    }
}

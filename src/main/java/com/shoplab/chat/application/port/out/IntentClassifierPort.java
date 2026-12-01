package com.shoplab.chat.application.port.out;

import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import reactor.core.publisher.Mono;

/**
 * Outbound port for classifying customer queries into retrieval intents (POLICY, PRODUCT, ORDER) and extracting
 * optional structured metadata filter hints (specs/LAB-36; swappable with ml-service in LAB-121).
 */
public interface IntentClassifierPort {

    Mono<IntentClassification> classify(IntentClassificationRequest request);
}

package com.shoplab.chat.infrastructure.out.intent;

import com.shoplab.chat.application.port.out.IntentClassifierException;
import com.shoplab.chat.application.port.out.IntentClassifierException.Kind;
import com.shoplab.chat.domain.model.enums.ModelIntentClass;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Checks an answer of {@code ml-service} against the contract before any of it is used: an answer that fails any rule is
 * discarded whole (specs/LAB-121, contracts/ml-service-client.md). The messages say which rule failed, never what the
 * answer or the request said.
 */
final class MlIntentResponseValidator {

    /** The sum of the probabilities may differ from 1 by this much (the service guarantees 1e-6; JSON may round). */
    private static final double SUM_TOLERANCE = 1e-3;
    private static final double TIE_TOLERANCE = 1e-12;

    /** One validated prediction: the class and its probability. */
    record Prediction(ModelIntentClass predictedClass, double confidence) {
    }

    /** The validated answer: the model version and one prediction per message, in order. */
    record Validated(String modelVersion, List<Prediction> predictions) {
    }

    /** The answer as the adapter reads it, before validation. */
    record Answer(String modelVersion, List<Result> results) {
    }

    /** One result of the answer as read. */
    record Result(String intent, Map<String, Double> probabilities) {
    }

    Validated validate(Answer answer, int expectedMessages) {
        if (answer == null) {
            throw invalid("the answer has no body");
        }
        if (answer.modelVersion() == null || answer.modelVersion().isBlank()) {
            throw invalid("the model version is missing");
        }
        if (answer.results() == null || answer.results().size() != expectedMessages) {
            throw invalid("the number of results differs from the number of messages");
        }
        List<Prediction> predictions = new ArrayList<>(expectedMessages);
        for (Result result : answer.results()) {
            predictions.add(validate(result));
        }
        return new Validated(answer.modelVersion(), List.copyOf(predictions));
    }

    private Prediction validate(Result result) {
        if (result == null) {
            throw invalid("a result is empty");
        }
        ModelIntentClass predicted = ModelIntentClass.fromExternalValue(result.intent())
                .orElseThrow(() -> invalid("a result names a class the contract does not have"));
        Map<String, Double> probabilities = result.probabilities();
        if (probabilities == null || probabilities.size() != ModelIntentClass.values().length) {
            throw invalid("a result does not carry exactly the five probabilities");
        }
        double sum = 0.0;
        double highest = Double.NEGATIVE_INFINITY;
        for (ModelIntentClass modelClass : ModelIntentClass.values()) {
            Double probability = probabilities.get(modelClass.externalValue());
            if (probability == null || !Double.isFinite(probability) || probability < 0.0 || probability > 1.0) {
                throw invalid("a probability is missing, not finite or outside [0, 1]");
            }
            sum += probability;
            highest = Math.max(highest, probability);
        }
        if (Math.abs(sum - 1.0) > SUM_TOLERANCE) {
            throw invalid("the probabilities of a result do not add up to 1");
        }
        double confidence = probabilities.get(predicted.externalValue());
        if (highest - confidence > TIE_TOLERANCE) {
            throw invalid("the predicted class is not the most probable one");
        }
        return new Prediction(predicted, confidence);
    }

    private static IntentClassifierException invalid(String reason) {
        return new IntentClassifierException(Kind.INVALID_RESPONSE, reason);
    }
}

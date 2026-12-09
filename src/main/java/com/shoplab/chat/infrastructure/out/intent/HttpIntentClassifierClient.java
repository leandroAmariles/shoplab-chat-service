package com.shoplab.chat.infrastructure.out.intent;

import com.shoplab.chat.application.port.out.IntentClassifierException;
import com.shoplab.chat.application.port.out.IntentClassifierException.Kind;
import com.shoplab.chat.application.port.out.IntentClassifierPort;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.constants.IntentRoutingConstants;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.ModelIntentClass;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import com.shoplab.chat.infrastructure.out.intent.MlIntentResponseValidator.Answer;
import com.shoplab.chat.infrastructure.out.intent.MlIntentResponseValidator.Prediction;
import com.shoplab.chat.infrastructure.out.intent.MlIntentResponseValidator.Result;
import com.shoplab.chat.infrastructure.out.intent.MlIntentResponseValidator.Validated;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import org.springframework.core.codec.DecodingException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

/**
 * Asks {@code ml-service} for the intent of the message and of the question before it in one call
 * ({@code POST /v1/intent}, specs/LAB-121, contracts/ml-service-client.md). The five classes of the model become the
 * three intents of LAB-36; {@code escalado} and {@code charla} have no filter and are reported as such. The model does
 * not extract filters, so the hints come from {@link IntentHintExtractor}. One attempt: the wait is bounded by whoever
 * subscribes, and every failure is the error of the {@code Mono}, an {@link IntentClassifierException} when the service
 * answered badly. Nothing of the request or the answer is logged.
 */
public class HttpIntentClassifierClient implements IntentClassifierPort {

    private static final String INTENT_PATH = "/v1/intent";

    private final WebClient client;
    private final IntentHintExtractor hintExtractor;
    private final MlIntentResponseValidator validator = new MlIntentResponseValidator();
    private final double confidenceThreshold;

    /**
     * @param confidenceThreshold the confidence the chat needs to use a prediction: it decides whether the previous
     *                            question has a known intent and whether a short follow-up inherits one
     */
    public HttpIntentClassifierClient(WebClient client, IntentHintExtractor hintExtractor,
            double confidenceThreshold) {
        this.client = client;
        this.hintExtractor = hintExtractor;
        this.confidenceThreshold = confidenceThreshold;
    }

    @Override
    public Mono<IntentClassification> classify(IntentClassificationRequest request) {
        return classifyAll(List.of(request)).map(results -> results.get(0));
    }

    @Override
    public Mono<List<IntentClassification>> classifyAll(List<IntentClassificationRequest> requests) {
        if (requests.isEmpty()) {
            return Mono.just(List.of());
        }
        List<Message> messages = new ArrayList<>();
        int[] currentAt = new int[requests.size()];
        for (int index = 0; index < requests.size(); index++) {
            IntentClassificationRequest request = requests.get(index);
            if (request.previousQuestion() != null && !request.previousQuestion().isBlank()) {
                messages.add(new Message(request.previousQuestion()));
            }
            currentAt[index] = messages.size();
            messages.add(new Message(request.message()));
        }
        return exchange(messages)
                .map(validated -> translate(requests, currentAt, validated));
    }

    @Override
    public boolean resolvesPreviousIntent() {
        return true;
    }

    private Mono<Validated> exchange(List<Message> messages) {
        return client.post()
                .uri(INTENT_PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new IntentRequest(messages))
                .retrieve()
                .onStatus(HttpStatusCode::isError, response -> response.releaseBody()
                        .then(Mono.error(() -> failureOf(response.statusCode()))))
                .bodyToMono(IntentResponse.class)
                .switchIfEmpty(Mono.error(() -> new IntentClassifierException(Kind.INVALID_RESPONSE, "no body")))
                .onErrorMap(HttpIntentClassifierClient::isUnreachable, error -> new IntentClassifierException(
                        Kind.UNREACHABLE, error.getClass().getSimpleName(), error))
                .onErrorMap(HttpIntentClassifierClient::isUnreadable, error -> new IntentClassifierException(
                        Kind.INVALID_RESPONSE, error.getClass().getSimpleName(), error))
                .map(response -> validator.validate(toAnswer(response), messages.size()));
    }

    private static IntentClassifierException failureOf(HttpStatusCode status) {
        Kind kind;
        if (status.value() == HttpStatus.SERVICE_UNAVAILABLE.value()) {
            kind = Kind.NOT_READY;
        } else if (status.value() == HttpStatus.PAYLOAD_TOO_LARGE.value()
                || status.value() == HttpStatus.UNPROCESSABLE_CONTENT.value()) {
            kind = Kind.REJECTED;
        } else {
            kind = Kind.SERVER_ERROR;
        }
        return new IntentClassifierException(kind, "status " + status.value());
    }

    private static boolean isUnreachable(Throwable error) {
        return error instanceof WebClientRequestException && !(error.getCause() instanceof TimeoutException);
    }

    /** A 2xx answer the codecs could not read: it is not what the contract promises. */
    private static boolean isUnreadable(Throwable error) {
        return error instanceof DecodingException
                || error instanceof WebClientResponseException response && !response.getStatusCode().isError();
    }

    private static Answer toAnswer(IntentResponse response) {
        List<Result> results = response.results() == null ? null : response.results().stream()
                .map(result -> result == null ? null : new Result(result.intent(), result.probabilities()))
                .toList();
        return new Answer(response.modelVersion(), results);
    }

    private List<IntentClassification> translate(List<IntentClassificationRequest> requests, int[] currentAt,
            Validated validated) {
        List<IntentClassification> classifications = new ArrayList<>(requests.size());
        for (int index = 0; index < requests.size(); index++) {
            IntentClassificationRequest request = requests.get(index);
            Prediction current = validated.predictions().get(currentAt[index]);
            boolean hasPrevious = request.previousQuestion() != null && !request.previousQuestion().isBlank();
            QueryIntent previous = hasPrevious ? confidentIntent(validated.predictions().get(currentAt[index] - 1))
                    : null;
            classifications.add(translate(request, current, validated.modelVersion(), previous));
        }
        return List.copyOf(classifications);
    }

    /** The intent of a prediction the chat would use: one that has a filter and is confident enough, else none. */
    private QueryIntent confidentIntent(Prediction prediction) {
        if (prediction.confidence() < confidenceThreshold) {
            return null;
        }
        return prediction.predictedClass().toQueryIntent().orElse(null);
    }

    private IntentClassification translate(IntentClassificationRequest request, Prediction prediction,
            String modelVersion, QueryIntent previous) {
        ModelIntentClass predicted = prediction.predictedClass();
        boolean unsure = prediction.confidence() < confidenceThreshold;
        if (unsure && request.shortFollowUp() && previous != null) {
            // The model cannot tell what a bare follow-up is about: it is about what the question before it was.
            double confidence = Math.max(IntentRoutingConstants.FOLLOW_UP_INHERITED_CONFIDENCE, confidenceThreshold);
            return new IntentClassification(previous, confidence, IntentRoutingConstants.ML_SERVICE_CLASSIFIER_ID,
                    IntentFallbackReason.NONE, hintExtractor.extract(previous, request.message()), modelVersion,
                    predicted, previous, null);
        }
        QueryIntent intent = predicted.toQueryIntent().orElse(null);
        if (intent == null) {
            return new IntentClassification(QueryIntent.POLICY, prediction.confidence(),
                    IntentRoutingConstants.ML_SERVICE_CLASSIFIER_ID, IntentFallbackReason.UNMAPPED_CLASS,
                    IntentFilterHints.empty(), modelVersion, predicted, previous, null);
        }
        return new IntentClassification(intent, prediction.confidence(),
                IntentRoutingConstants.ML_SERVICE_CLASSIFIER_ID, IntentFallbackReason.NONE,
                hintExtractor.extract(intent, request.message()), modelVersion, predicted, previous, null);
    }

    private record IntentRequest(List<Message> messages) {
    }

    private record Message(String text) {
    }

    private record IntentResponse(String modelVersion, List<ResultDto> results) {
    }

    private record ResultDto(String intent, Map<String, Double> probabilities) {
    }
}

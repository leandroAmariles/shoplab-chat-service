package com.shoplab.chat.infrastructure.out.intent;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import com.shoplab.chat.domain.model.constants.IntentRoutingConstants;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.ModelIntentClass;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * The short follow-up of LAB-36 with the model: a message that says too little to be classified on its own takes the
 * intent of the question before it (specs/LAB-121, research R12).
 */
class HttpIntentClassifierClientFollowUpTests {

    private static final double THRESHOLD = 0.60;
    private static final String PREVIOUS = "¿cuál es el plazo para devolver?";
    private static final String FOLLOW_UP = "¿y por correo?";
    private static WireMockServer server;

    @BeforeAll
    static void start() {
        server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
    }

    @AfterAll
    static void stop() {
        server.stop();
    }

    @BeforeEach
    void reset() {
        server.resetAll();
    }

    private HttpIntentClassifierClient client(double threshold) {
        return new HttpIntentClassifierClient(WebClient.builder().baseUrl(server.baseUrl()).build(),
                new IntentHintExtractor(), threshold);
    }

    private static String row(String intent, double politica, double producto, double pedido, double escalado,
            double charla) {
        return "{\"intent\":\"" + intent + "\",\"probabilities\":{\"politica\":" + politica + ",\"producto\":"
                + producto + ",\"pedido\":" + pedido + ",\"escalado\":" + escalado + ",\"charla\":" + charla + "}}";
    }

    private void answer(String previous, String current) {
        server.stubFor(post(urlEqualTo("/v1/intent")).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"modelVersion\":\"3\",\"results\":[" + previous + "," + current + "]}")));
    }

    private IntentClassification classify(HttpIntentClassifierClient client, boolean shortFollowUp) {
        return client.classify(new IntentClassificationRequest(FOLLOW_UP, null, shortFollowUp, PREVIOUS)).block();
    }

    private static final String CONFIDENT_POLICY = row("politica", 0.85, 0.05, 0.05, 0.03, 0.02);
    private static final String UNSURE = row("producto", 0.25, 0.30, 0.25, 0.10, 0.10);

    @Test
    void aShortFollowUpTheModelIsUnsureAboutInheritsTheIntentOfThePreviousQuestion() {
        answer(CONFIDENT_POLICY, UNSURE);

        IntentClassification classification = classify(client(THRESHOLD), true);

        assertThat(classification.intent()).isEqualTo(QueryIntent.POLICY);
        assertThat(classification.confidence()).isEqualTo(IntentRoutingConstants.FOLLOW_UP_INHERITED_CONFIDENCE);
        assertThat(classification.fallbackReason()).isEqualTo(IntentFallbackReason.NONE);
        assertThat(classification.classifierId()).isEqualTo(IntentRoutingConstants.ML_SERVICE_CLASSIFIER_ID);
        assertThat(classification.modelVersion()).isEqualTo("3");
        assertThat(classification.predictedClass()).isEqualTo(ModelIntentClass.PRODUCTO);
        assertThat(classification.previousIntent()).isEqualTo(QueryIntent.POLICY);
    }

    @Test
    void theInheritedConfidenceNeverFallsBelowTheThresholdOrTheInheritanceWouldDoNothing() {
        answer(row("politica", 0.95, 0.02, 0.01, 0.01, 0.01), UNSURE);

        IntentClassification classification = classify(client(0.90), true);

        assertThat(classification.intent()).isEqualTo(QueryIntent.POLICY);
        assertThat(classification.confidence()).isEqualTo(0.90);
    }

    @Test
    void aFollowUpTheModelIsSureAboutKeepsItsOwnIntent() {
        answer(CONFIDENT_POLICY, row("producto", 0.05, 0.85, 0.05, 0.03, 0.02));

        IntentClassification classification = classify(client(THRESHOLD), true);

        assertThat(classification.intent()).isEqualTo(QueryIntent.PRODUCT);
        assertThat(classification.confidence()).isEqualTo(0.85);
        assertThat(classification.previousIntent()).isEqualTo(QueryIntent.POLICY);
    }

    @Test
    void nothingIsInheritedWhenTheMessageIsNotAShortFollowUp() {
        answer(CONFIDENT_POLICY, UNSURE);

        IntentClassification classification = classify(client(THRESHOLD), false);

        assertThat(classification.intent()).isEqualTo(QueryIntent.PRODUCT);
        assertThat(classification.confidence()).isEqualTo(0.30);
        assertThat(classification.previousIntent()).isEqualTo(QueryIntent.POLICY);
    }

    @Test
    void nothingIsInheritedWhenThePreviousQuestionWasNotConfident() {
        answer(row("politica", 0.30, 0.25, 0.25, 0.10, 0.10), UNSURE);

        IntentClassification classification = classify(client(THRESHOLD), true);

        assertThat(classification.confidence()).isEqualTo(0.30);
        assertThat(classification.previousIntent()).isNull();
    }

    @Test
    void nothingIsInheritedFromAnEscalationOrSmallTalkQuestion() {
        answer(row("escalado", 0.02, 0.02, 0.05, 0.90, 0.01), UNSURE);

        IntentClassification classification = classify(client(THRESHOLD), true);

        assertThat(classification.confidence()).isEqualTo(0.30);
        assertThat(classification.previousIntent()).isNull();
    }

    @Test
    void anUnsureEscalationTakesTheIntentOfThePreviousQuestionToo() {
        answer(CONFIDENT_POLICY, row("escalado", 0.25, 0.20, 0.20, 0.30, 0.05));

        IntentClassification classification = classify(client(THRESHOLD), true);

        assertThat(classification.intent()).isEqualTo(QueryIntent.POLICY);
        assertThat(classification.fallbackReason()).isEqualTo(IntentFallbackReason.NONE);
        assertThat(classification.predictedClass()).isEqualTo(ModelIntentClass.ESCALADO);
    }

    @Test
    void theHintsOfTheInheritedIntentComeFromTheFollowUpMessage() {
        answer(row("producto", 0.05, 0.85, 0.05, 0.03, 0.02), UNSURE);

        IntentClassification classification = client(THRESHOLD)
                .classify(new IntentClassificationRequest("¿y en stock?", null, true, "busco zapatillas")).block();

        assertThat(classification.intent()).isEqualTo(QueryIntent.PRODUCT);
        assertThat(classification.hints().inStock()).isTrue();
    }
}

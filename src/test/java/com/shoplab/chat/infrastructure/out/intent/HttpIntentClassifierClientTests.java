package com.shoplab.chat.infrastructure.out.intent;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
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
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;

/**
 * The call to {@code ml-service}: the body it sends, the intent it reads and how the five classes of the model become
 * the intents of LAB-36 (specs/LAB-121, contracts/ml-service-client.md).
 */
class HttpIntentClassifierClientTests {

    private static final double THRESHOLD = 0.60;
    private static WireMockServer server;
    private HttpIntentClassifierClient client;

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
    void setUp() {
        server.resetAll();
        client = new HttpIntentClassifierClient(WebClient.builder().baseUrl(server.baseUrl()).build(),
                new IntentHintExtractor(), THRESHOLD);
    }

    /** One result per probability row, each as {@code [politica, producto, pedido, escalado, charla]}. */
    private void answer(String version, double[]... rows) {
        StringBuilder results = new StringBuilder();
        String[] classes = {"politica", "producto", "pedido", "escalado", "charla"};
        for (double[] row : rows) {
            int best = 0;
            for (int i = 1; i < row.length; i++) {
                if (row[i] > row[best]) {
                    best = i;
                }
            }
            if (!results.isEmpty()) {
                results.append(',');
            }
            results.append("{\"intent\":\"").append(classes[best]).append("\",\"probabilities\":{");
            for (int i = 0; i < classes.length; i++) {
                results.append(i == 0 ? "" : ",").append('"').append(classes[i]).append("\":").append(row[i]);
            }
            results.append("}}");
        }
        server.stubFor(post(urlEqualTo("/v1/intent")).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("{\"modelVersion\":\"" + version + "\",\"results\":[" + results + "]}")));
    }

    private static IntentClassificationRequest request(String message) {
        return new IntentClassificationRequest(message, null, false);
    }

    private IntentClassification classify(IntentClassificationRequest request) {
        return client.classify(request).block();
    }

    @Test
    void aPolicyPredictionIsAPolicyIntentWithTheProbabilityOfTheClassAsConfidence() {
        answer("3", new double[] {0.81, 0.05, 0.08, 0.04, 0.02});

        IntentClassification classification = classify(request("¿cuál es el plazo para devolver un producto?"));

        assertThat(classification.intent()).isEqualTo(QueryIntent.POLICY);
        assertThat(classification.confidence()).isEqualTo(0.81);
        assertThat(classification.fallbackReason()).isEqualTo(IntentFallbackReason.NONE);
        assertThat(classification.classifierId()).isEqualTo(IntentRoutingConstants.ML_SERVICE_CLASSIFIER_ID);
        assertThat(classification.modelVersion()).isEqualTo("3");
        assertThat(classification.predictedClass()).isEqualTo(ModelIntentClass.POLITICA);
        assertThat(classification.hints().topics()).contains("returns");
    }

    @Test
    void aProductPredictionCarriesThePriceCapOfTheMessage() {
        answer("3", new double[] {0.05, 0.85, 0.05, 0.03, 0.02});

        IntentClassification classification = classify(request("busco zapatillas por menos de 200"));

        assertThat(classification.intent()).isEqualTo(QueryIntent.PRODUCT);
        assertThat(classification.predictedClass()).isEqualTo(ModelIntentClass.PRODUCTO);
        assertThat(classification.hints().maxPrice()).isEqualByComparingTo(new BigDecimal("200"));
        assertThat(classification.hints().category()).isEqualTo("fashion_shoes");
    }

    @Test
    void anOrderPredictionIsAnOrderIntent() {
        answer("3", new double[] {0.04, 0.02, 0.90, 0.03, 0.01});

        IntentClassification classification = classify(request("¿dónde está mi pedido #12345?"));

        assertThat(classification.intent()).isEqualTo(QueryIntent.ORDER);
        assertThat(classification.confidence()).isEqualTo(0.90);
        assertThat(classification.predictedClass()).isEqualTo(ModelIntentClass.PEDIDO);
    }

    @Test
    void escalationAndSmallTalkHaveNoFilterButTheClassIsKept() {
        answer("3", new double[] {0.02, 0.02, 0.05, 0.90, 0.01});
        IntentClassification escalation = classify(request("quiero hablar con una persona"));
        answer("3", new double[] {0.01, 0.02, 0.02, 0.05, 0.90});
        IntentClassification smallTalk = classify(request("gracias por todo"));

        assertThat(escalation.isFallback()).isTrue();
        assertThat(escalation.fallbackReason()).isEqualTo(IntentFallbackReason.UNMAPPED_CLASS);
        assertThat(escalation.predictedClass()).isEqualTo(ModelIntentClass.ESCALADO);
        assertThat(escalation.confidence()).isEqualTo(0.90);
        assertThat(escalation.hints().topics()).isEmpty();
        assertThat(escalation.modelVersion()).isEqualTo("3");
        assertThat(smallTalk.fallbackReason()).isEqualTo(IntentFallbackReason.UNMAPPED_CLASS);
        assertThat(smallTalk.predictedClass()).isEqualTo(ModelIntentClass.CHARLA);
    }

    @Test
    void aLowConfidencePredictionIsReportedAsItIsForTheMapperToJudge() {
        answer("3", new double[] {0.30, 0.25, 0.25, 0.10, 0.10});

        IntentClassification classification = classify(request("no sé qué necesito"));

        assertThat(classification.fallbackReason()).isEqualTo(IntentFallbackReason.NONE);
        assertThat(classification.confidence()).isEqualTo(0.30);
        assertThat(classification.intent()).isEqualTo(QueryIntent.POLICY);
    }

    @Test
    void sendsOneMessageWithoutLanguageToThePublishedRoute() {
        answer("3", new double[] {0.81, 0.05, 0.08, 0.04, 0.02});

        classify(request("¿cuál es el plazo?"));

        server.verify(1, postRequestedFor(urlEqualTo("/v1/intent"))
                .withRequestBody(equalToJson("{\"messages\":[{\"text\":\"¿cuál es el plazo?\"}]}", false, false)));
    }

    @Test
    void sendsThePreviousQuestionAndTheMessageInOneCallWithThePreviousFirst() {
        answer("3", new double[] {0.85, 0.05, 0.05, 0.03, 0.02}, new double[] {0.05, 0.05, 0.80, 0.05, 0.05});

        IntentClassification classification = classify(
                new IntentClassificationRequest("¿y en cuántas cuotas?", null, true, "¿dónde está mi pedido?"));

        server.verify(1, postRequestedFor(urlEqualTo("/v1/intent")));
        server.verify(postRequestedFor(urlEqualTo("/v1/intent")).withRequestBody(equalToJson(
                "{\"messages\":[{\"text\":\"¿dónde está mi pedido?\"},{\"text\":\"¿y en cuántas cuotas?\"}]}",
                false, false)));
        assertThat(classification.intent()).isEqualTo(QueryIntent.ORDER);
        assertThat(classification.confidence()).isEqualTo(0.80);
        assertThat(classification.previousIntent()).isEqualTo(QueryIntent.POLICY);
    }

    @Test
    void classifyAllMakesOneCallForSeveralRequestsAndKeepsTheirOrder() {
        answer("3", new double[] {0.85, 0.05, 0.05, 0.03, 0.02}, new double[] {0.05, 0.85, 0.05, 0.03, 0.02});

        List<IntentClassification> results = client.classifyAll(List.of(request("uno"), request("dos"))).block();

        server.verify(1, postRequestedFor(urlEqualTo("/v1/intent")));
        assertThat(results).extracting(IntentClassification::intent)
                .containsExactly(QueryIntent.POLICY, QueryIntent.PRODUCT);
    }

    @Test
    void anUnconfidentPreviousQuestionLeavesThePreviousIntentUnknown() {
        answer("3", new double[] {0.30, 0.25, 0.25, 0.10, 0.10}, new double[] {0.05, 0.05, 0.80, 0.05, 0.05});

        IntentClassification classification = classify(
                new IntentClassificationRequest("¿dónde está mi pedido?", null, false, "bla bla"));

        assertThat(classification.previousIntent()).isNull();
    }

    @Test
    void aPreviousQuestionWithoutAFilterLeavesThePreviousIntentUnknown() {
        answer("3", new double[] {0.02, 0.02, 0.05, 0.90, 0.01}, new double[] {0.05, 0.05, 0.80, 0.05, 0.05});

        IntentClassification classification = classify(
                new IntentClassificationRequest("¿dónde está mi pedido?", null, false, "quiero un agente"));

        assertThat(classification.previousIntent()).isNull();
    }

    @Test
    void aBlankPreviousQuestionIsNotSent() {
        answer("3", new double[] {0.85, 0.05, 0.05, 0.03, 0.02});

        classify(new IntentClassificationRequest("¿cuál es el plazo?", null, false, "   "));

        server.verify(postRequestedFor(urlEqualTo("/v1/intent")).withRequestBody(
                equalToJson("{\"messages\":[{\"text\":\"¿cuál es el plazo?\"}]}", false, false)));
    }

    @Test
    void anEmptyListOfRequestsMakesNoCall() {
        StepVerifier.create(client.classifyAll(List.of()))
                .assertNext(results -> assertThat(results).isEmpty())
                .verifyComplete();

        server.verify(0, postRequestedFor(urlEqualTo("/v1/intent")));
    }

    @Test
    void itResolvesThePreviousIntentItself() {
        assertThat(client.resolvesPreviousIntent()).isTrue();
    }
}

package com.shoplab.chat.config;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.shoplab.chat.application.port.out.IntentClassifierPort;
import com.shoplab.chat.application.usecase.IntentPreviewRouter;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.infrastructure.out.intent.HttpIntentClassifierClient;
import com.shoplab.chat.infrastructure.out.intent.RuleBasedIntentClassifier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/**
 * The classifier is chosen by configuration and a wrong configuration stops the start naming the property
 * (specs/LAB-121, US6): the rules by default, {@code ml-service} on request, and no call to it when the rules are
 * in service.
 */
class IntentClassifierConfigTests {

    private static WireMockServer mlService;

    @Configuration
    @EnableConfigurationProperties({IntentRoutingProperties.class, RagProperties.class})
    static class Properties {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(Properties.class, IntentClassifierConfig.class)
            .withBean(ChatModel.class, () -> Mockito.mock(ChatModel.class));

    @BeforeAll
    static void start() {
        mlService = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        mlService.start();
    }

    @AfterAll
    static void stop() {
        mlService.stop();
    }

    private static String failureOf(org.springframework.boot.test.context.assertj.AssertableApplicationContext context) {
        Throwable failure = context.getStartupFailure();
        assertThat(failure).as("the context must fail to start").isNotNull();
        StringBuilder messages = new StringBuilder();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            messages.append(cause.getMessage()).append(' ');
        }
        return messages.toString();
    }

    @Test
    void byDefaultTheRulesClassifyAndNothingIsAskedOfMlService() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(IntentClassifierPort.class);
            IntentClassifierPort classifier = context.getBean(IntentClassifierPort.class);
            assertThat(classifier).isInstanceOf(RuleBasedIntentClassifier.class);
            assertThat(classifier.resolvesPreviousIntent()).isFalse();
        });
    }

    @Test
    void withTheRulesNoCallReachesMlServiceEvenIfItsUrlIsSet() {
        mlService.resetAll();
        mlService.stubFor(post(urlEqualTo("/v1/intent")).willReturn(aResponse().withStatus(200)));
        runner.withPropertyValues("shoplab.chat.intent-routing.classifier=rules",
                        "shoplab.chat.intent-routing.model-base-url=" + mlService.baseUrl())
                .run(context -> {
                    IntentClassifierPort classifier = context.getBean(IntentClassifierPort.class);

                    classifier.classify(new IntentClassificationRequest("¿cuál es el plazo para devolver?", null, false))
                            .block();

                    assertThat(classifier).isInstanceOf(RuleBasedIntentClassifier.class);
                    mlService.verify(0, postRequestedFor(urlEqualTo("/v1/intent")));
                });
    }

    @Test
    void theModelOnRequestIsTheHttpClientAndResolvesThePreviousIntentItself() {
        runner.withPropertyValues("shoplab.chat.intent-routing.classifier=model",
                        "shoplab.chat.intent-routing.model-base-url=" + mlService.baseUrl())
                .run(context -> {
                    IntentClassifierPort classifier = context.getBean(IntentClassifierPort.class);

                    assertThat(classifier).isInstanceOf(HttpIntentClassifierClient.class);
                    assertThat(classifier.resolvesPreviousIntent()).isTrue();
                });
    }

    @Test
    void theModelThresholdIsOptionalAndAnEmptyValueMeansNotDefined() {
        runner.withPropertyValues("shoplab.chat.intent-routing.classifier=model",
                        "shoplab.chat.intent-routing.model-base-url=" + mlService.baseUrl(),
                        "shoplab.chat.intent-routing.model-confidence-threshold=")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    IntentRoutingProperties routing = context.getBean(IntentRoutingProperties.class);
                    assertThat(routing.modelConfidenceThreshold()).isNull();
                    assertThat(routing.effectiveConfidenceThreshold()).isEqualTo(0.60);
                });
    }

    @Test
    void theModelWithoutAUrlDoesNotStartAndTheMessageNamesTheProperty() {
        runner.withPropertyValues("shoplab.chat.intent-routing.classifier=model").run(context ->
                assertThat(failureOf(context)).contains("shoplab.chat.intent-routing.model-base-url"));
    }

    @Test
    void anUrlThatIsNotAbsoluteDoesNotStartEither() {
        runner.withPropertyValues("shoplab.chat.intent-routing.classifier=model",
                "shoplab.chat.intent-routing.model-base-url=ml-service:8000").run(context ->
                assertThat(failureOf(context)).contains("shoplab.chat.intent-routing.model-base-url"));
    }

    @Test
    void anUnknownClassifierDoesNotStartAndTheMessageNamesTheProperty() {
        runner.withPropertyValues("shoplab.chat.intent-routing.classifier=banana").run(context ->
                assertThat(failureOf(context)).contains("shoplab.chat.intent-routing.classifier"));
    }

    @Test
    void aThresholdOutOfRangeDoesNotStartAndTheMessageNamesTheProperty() {
        runner.withPropertyValues("shoplab.chat.intent-routing.model-confidence-threshold=1.5").run(context ->
                assertThat(failureOf(context)).contains("model-confidence-threshold"));
        runner.withPropertyValues("shoplab.chat.intent-routing.confidence-threshold=-0.1").run(context ->
                assertThat(failureOf(context)).contains("confidence-threshold"));
    }

    @Test
    void aNonPositiveTimeoutKeepsTheDefaultOfLab36() {
        runner.withPropertyValues("shoplab.chat.intent-routing.classifier-timeout=0s").run(context ->
                assertThat(context.getBean(IntentRoutingProperties.class).classifierTimeout())
                        .isEqualTo(IntentRoutingProperties.DEFAULT_CLASSIFIER_TIMEOUT));
    }

    @Test
    void withTheRoutingDisabledNoProviderClassifiesAndTheMapperFallsBackToDisabled() {
        runner.withPropertyValues("shoplab.chat.intent-routing.enabled=false",
                        "shoplab.chat.intent-routing.classifier=model",
                        "shoplab.chat.intent-routing.model-base-url=" + mlService.baseUrl())
                .run(context -> {
                    IntentRoutingProperties routing = context.getBean(IntentRoutingProperties.class);
                    com.shoplab.chat.application.usecase.IntentFilterMapper.RoutingPlan plan =
                            new com.shoplab.chat.application.usecase.IntentFilterMapper(routing).map(null, 0.6);

                    assertThat(plan.effectiveClassification().fallbackReason())
                            .isEqualTo(IntentFallbackReason.DISABLED);
                    assertThat(plan.initialFilter().isDefaultKnowledge()).isTrue();
                });
    }

    @Test
    void thePreviewRouterExistsOnlyWhereThePreviewIsEnabled() {
        runner.run(context -> assertThat(context).doesNotHaveBean(IntentPreviewRouter.class));
        runner.withPropertyValues("shoplab.chat.query-rewrite.preview-enabled=true")
                .run(context -> assertThat(context).hasSingleBean(IntentPreviewRouter.class));
    }

    @Test
    void theLanguageModelClassifierIsNeverABeanOfThePort() {
        runner.withPropertyValues("shoplab.chat.query-rewrite.preview-enabled=true")
                .run(context -> assertThat(context.getBeansOfType(IntentClassifierPort.class)).hasSize(1));
    }
}

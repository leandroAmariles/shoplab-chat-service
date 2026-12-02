package com.shoplab.chat.infrastructure.out.intent;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import com.shoplab.chat.domain.model.constants.IntentRoutingConstants;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import reactor.test.StepVerifier;

class RuleBasedIntentClassifierTests {

    private final RuleBasedIntentClassifier classifier = new RuleBasedIntentClassifier();

    private IntentClassification classify(String message) {
        return classifier.classify(new IntentClassificationRequest(message, null, false)).block();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "¿Cuántos días tengo para devolver un producto?",
            "Cuál es la política de devolución",
            "Como funciona a garantia legal?",
            "¿Qué métodos de pago aceptan?",
            "Política de privacidad y cookies",
            "¿Cuál es el costo de envío?"
    })
    void classifiesBilingualPolicyMessagesCorrectly(String message) {
        StepVerifier.create(classifier.classify(new IntentClassificationRequest(message, null, false)))
                .assertNext(result -> {
                    assertThat(result.intent()).isEqualTo(QueryIntent.POLICY);
                    assertThat(result.fallbackReason()).isEqualTo(IntentFallbackReason.NONE);
                    assertThat(result.confidence()).isGreaterThanOrEqualTo(0.60);
                    assertThat(result.classifierId()).isEqualTo(IntentRoutingConstants.RULE_BASED_CLASSIFIER_ID);
                })
                .verifyComplete();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Busco zapatillas para lluvia",
            "Quero comprar um relógio esportivo",
            "¿Tienen mochila para portátil disponible?",
            "Procuro tênis até 200",
            "Quiero comprar auriculares en stock"
    })
    void classifiesBilingualProductMessagesCorrectly(String message) {
        StepVerifier.create(classifier.classify(new IntentClassificationRequest(message, null, false)))
                .assertNext(result -> {
                    assertThat(result.intent()).isEqualTo(QueryIntent.PRODUCT);
                    assertThat(result.fallbackReason()).isEqualTo(IntentFallbackReason.NONE);
                    assertThat(result.confidence()).isGreaterThanOrEqualTo(0.60);
                })
                .verifyComplete();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "¿Cómo puedo rastrear mi pedido?",
            "Onde está meu pedido #12345?",
            "Mi pedido llegó dañado",
            "Quiero cancelar mi pedido",
            "Cuál es el status do pedido ORD-9021"
    })
    void classifiesBilingualOrderMessagesCorrectly(String message) {
        StepVerifier.create(classifier.classify(new IntentClassificationRequest(message, null, false)))
                .assertNext(result -> {
                    assertThat(result.intent()).isEqualTo(QueryIntent.ORDER);
                    assertThat(result.fallbackReason()).isEqualTo(IntentFallbackReason.NONE);
                    assertThat(result.confidence()).isGreaterThanOrEqualTo(0.60);
                })
                .verifyComplete();
    }

    @Test
    void stripsLeadingCourtesyInMixedMessageAndClassifiesAsProduct() {
        IntentClassification result = classify("hola, busco zapatillas para lluvia");

        assertThat(result.intent()).isEqualTo(QueryIntent.PRODUCT);
        assertThat(result.fallbackReason()).isEqualTo(IntentFallbackReason.NONE);
        assertThat(result.hints().category()).isEqualTo("fashion_shoes");
    }

    @Test
    void disambiguatesPolicyActionCombinedWithProductNounAsPolicy() {
        IntentClassification returnsShoes = classify("¿Cómo puedo devolver zapatos?");
        IntentClassification warrantyWatch = classify("garantia de reloj");

        assertThat(returnsShoes.intent()).isEqualTo(QueryIntent.POLICY);
        assertThat(returnsShoes.hints().topics()).contains("returns");
        assertThat(warrantyWatch.intent()).isEqualTo(QueryIntent.POLICY);
        assertThat(warrantyWatch.hints().topics()).contains("warranty");
    }

    @Test
    void extractsDeterministicPolicyAndProductHints() {
        IntentClassification policy = classify("Preguntas frecuentes sobre devolución y reembolso");
        assertThat(policy.hints().topics()).containsExactly("returns");
        assertThat(policy.hints().documentType()).isEqualTo("faq");

        IntentClassification product = classify("Busco zapatillas por menos de 200 en stock");
        assertThat(product.intent()).isEqualTo(QueryIntent.PRODUCT);
        assertThat(product.hints().category()).isEqualTo("fashion_shoes");
        assertThat(product.hints().maxPrice()).isEqualByComparingTo(new BigDecimal("200"));
        assertThat(product.hints().inStock()).isTrue();

        IntentClassification rangedProduct = classify("Busco reloj entre 50 y 150.50");
        assertThat(rangedProduct.hints().category()).isEqualTo("watches_gifts");
        assertThat(rangedProduct.hints().minPrice()).isEqualByComparingTo(new BigDecimal("50"));
        assertThat(rangedProduct.hints().maxPrice()).isEqualByComparingTo(new BigDecimal("150.50"));
    }

    @Test
    void ignoresInvertedPriceRangeHintsSafely() {
        IntentClassification result = classify("Busco reloj entre 300 y 100");

        assertThat(result.intent()).isEqualTo(QueryIntent.PRODUCT);
        assertThat(result.hints().minPrice()).isNull();
        assertThat(result.hints().maxPrice()).isNull();
    }

    @Test
    void returnsLowConfidenceFallbackForAmbiguousMessagesAndPureCourtesies() {
        IntentClassification joke = classify("Cuéntame un chiste");
        assertThat(joke.intent()).isEqualTo(QueryIntent.POLICY);
        assertThat(joke.fallbackReason()).isEqualTo(IntentFallbackReason.LOW_CONFIDENCE);
        assertThat(joke.isFallback()).isTrue();

        for (String courtesy : new String[] {"hola", "buenos días", "gracias", "obrigado", "adiós"}) {
            IntentClassification result = classify(courtesy);
            assertThat(result.intent()).isEqualTo(QueryIntent.POLICY);
            assertThat(result.isFallback()).isTrue();
        }
    }

    @Test
    void inheritsPreviousIntentForShortFollowUpWhenStandaloneConfidenceIsLow() {
        IntentClassification followUp = classifier.classify(
                new IntentClassificationRequest("¿y si es internacional?", QueryIntent.POLICY, true)).block();
        assertThat(followUp).isNotNull();
        assertThat(followUp.intent()).isEqualTo(QueryIntent.POLICY);
        assertThat(followUp.fallbackReason()).isEqualTo(IntentFallbackReason.NONE);

        IntentClassification cheaper = classifier.classify(
                new IntentClassificationRequest("¿y más baratas en stock?", QueryIntent.PRODUCT, true)).block();
        assertThat(cheaper).isNotNull();
        assertThat(cheaper.intent()).isEqualTo(QueryIntent.PRODUCT);
        assertThat(cheaper.hints().inStock()).isTrue();
    }

    @Test
    void classificationIsDeterministicAcrossRepeatedInvocations() {
        String message = "Busco mochila por menos de 180 en stock";
        IntentClassification first = classify(message);
        IntentClassification second = classify(message);

        assertThat(first).isEqualTo(second);
    }
}

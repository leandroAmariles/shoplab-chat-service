package com.shoplab.chat.infrastructure.out.intent;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** The hints are the ones LAB-36 extracts, for the intent somebody else chose (specs/LAB-121, research R4). */
class IntentHintExtractorTests {

    private final IntentHintExtractor extractor = new IntentHintExtractor();

    @Test
    void aPolicyQuestionGetsItsTopic() {
        IntentFilterHints hints = extractor.extract(QueryIntent.POLICY, "¿Cuál es el plazo para devolver un producto?");

        assertThat(hints.topics()).contains("returns");
        assertThat(hints.documentType()).isEqualTo("policy");
    }

    @Test
    void aProductQuestionGetsAPriceCap() {
        IntentFilterHints hints = extractor.extract(QueryIntent.PRODUCT, "busco zapatillas por menos de 200");

        assertThat(hints.maxPrice()).isEqualByComparingTo(new BigDecimal("200"));
        assertThat(hints.minPrice()).isNull();
    }

    @Test
    void aProductQuestionGetsAPriceRange() {
        IntentFilterHints hints = extractor.extract(QueryIntent.PRODUCT, "una silla entre 100 y 300");

        assertThat(hints.minPrice()).isEqualByComparingTo(new BigDecimal("100"));
        assertThat(hints.maxPrice()).isEqualByComparingTo(new BigDecimal("300"));
    }

    @Test
    void aProductQuestionGetsAMinimumPrice() {
        assertThat(extractor.extract(QueryIntent.PRODUCT, "algo por encima de 50").minPrice())
                .isEqualByComparingTo(new BigDecimal("50"));
    }

    @Test
    void aProductQuestionGetsStockAvailability() {
        assertThat(extractor.extract(QueryIntent.PRODUCT, "zapatillas en stock").inStock()).isTrue();
        assertThat(extractor.extract(QueryIntent.PRODUCT, "zapatillas agotadas sin stock").inStock()).isFalse();
    }

    @Test
    void aProductQuestionGetsItsCategory() {
        assertThat(extractor.extract(QueryIntent.PRODUCT, "busco zapatillas para correr").category())
                .isEqualTo("fashion_shoes");
    }

    @Test
    void anOrderQuestionHasNoHints() {
        assertThat(extractor.extract(QueryIntent.ORDER, "¿dónde está mi pedido #12345?"))
                .isEqualTo(IntentFilterHints.empty());
    }

    @Test
    void aMessageWithNothingToExtractHasNoHints() {
        assertThat(extractor.extract(QueryIntent.PRODUCT, "hola").hasExplicitProductConstraints()).isFalse();
        assertThat(extractor.extract(QueryIntent.POLICY, "hola").topics()).isEmpty();
    }

    @Test
    void courtesiesBeforeTheQuestionDoNotGetInTheWay() {
        assertThat(extractor.extract(QueryIntent.PRODUCT, "hola, busco zapatillas por menos de 80").maxPrice())
                .isEqualByComparingTo(new BigDecimal("80"));
    }

    @Test
    void noIntentOrNoMessageHasNoHints() {
        assertThat(extractor.extract(null, "algo")).isEqualTo(IntentFilterHints.empty());
        assertThat(extractor.extract(QueryIntent.PRODUCT, null)).isEqualTo(IntentFilterHints.empty());
        assertThat(extractor.extract(QueryIntent.PRODUCT, "   ")).isEqualTo(IntentFilterHints.empty());
    }
}

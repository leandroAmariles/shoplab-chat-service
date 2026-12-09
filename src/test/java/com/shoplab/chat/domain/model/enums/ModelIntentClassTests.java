package com.shoplab.chat.domain.model.enums;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The five classes of {@code ml-service} and which of them have a retrieval filter (specs/LAB-121, R3). */
class ModelIntentClassTests {

    @Test
    void translatesTheThreeClassesWithAFilter() {
        assertThat(ModelIntentClass.POLITICA.toQueryIntent()).contains(QueryIntent.POLICY);
        assertThat(ModelIntentClass.PRODUCTO.toQueryIntent()).contains(QueryIntent.PRODUCT);
        assertThat(ModelIntentClass.PEDIDO.toQueryIntent()).contains(QueryIntent.ORDER);
    }

    @Test
    void escalationAndSmallTalkHaveNoFilter() {
        assertThat(ModelIntentClass.ESCALADO.toQueryIntent()).isEmpty();
        assertThat(ModelIntentClass.CHARLA.toQueryIntent()).isEmpty();
    }

    @Test
    void readsTheValuesOfTheContract() {
        for (ModelIntentClass modelClass : ModelIntentClass.values()) {
            assertThat(ModelIntentClass.fromExternalValue(modelClass.externalValue())).contains(modelClass);
        }
        assertThat(ModelIntentClass.POLITICA.externalValue()).isEqualTo("politica");
    }

    @ParameterizedTest
    @ValueSource(strings = {"POLITICA", "Politica", "policy", "", " politica", "sexta"})
    void anythingElseIsNotAClass(String value) {
        assertThat(ModelIntentClass.fromExternalValue(value)).isEmpty();
    }

    @Test
    void nullIsNotAClass() {
        assertThat(ModelIntentClass.fromExternalValue(null)).isEmpty();
    }
}

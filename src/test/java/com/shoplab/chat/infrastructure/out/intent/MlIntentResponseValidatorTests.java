package com.shoplab.chat.infrastructure.out.intent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shoplab.chat.application.port.out.IntentClassifierException;
import com.shoplab.chat.application.port.out.IntentClassifierException.Kind;
import com.shoplab.chat.domain.model.enums.ModelIntentClass;
import com.shoplab.chat.infrastructure.out.intent.MlIntentResponseValidator.Answer;
import com.shoplab.chat.infrastructure.out.intent.MlIntentResponseValidator.Result;
import com.shoplab.chat.infrastructure.out.intent.MlIntentResponseValidator.Validated;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** One case per rule of contracts/ml-service-client.md: an answer that breaks any of them is discarded whole. */
class MlIntentResponseValidatorTests {

    private final MlIntentResponseValidator validator = new MlIntentResponseValidator();

    private static Map<String, Double> probabilities(double politica, double producto, double pedido,
            double escalado, double charla) {
        Map<String, Double> map = new LinkedHashMap<>();
        map.put("politica", politica);
        map.put("producto", producto);
        map.put("pedido", pedido);
        map.put("escalado", escalado);
        map.put("charla", charla);
        return map;
    }

    private static Result policy() {
        return new Result("politica", probabilities(0.81, 0.05, 0.08, 0.04, 0.02));
    }

    private void assertInvalid(Answer answer, int messages) {
        assertThatThrownBy(() -> validator.validate(answer, messages))
                .isInstanceOfSatisfying(IntentClassifierException.class,
                        failure -> assertThat(failure.kind()).isEqualTo(Kind.INVALID_RESPONSE));
    }

    @Test
    void acceptsAValidAnswerAndTakesTheProbabilityOfTheChosenClass() {
        Validated validated = validator.validate(new Answer("3", List.of(policy())), 1);

        assertThat(validated.modelVersion()).isEqualTo("3");
        assertThat(validated.predictions()).singleElement().satisfies(prediction -> {
            assertThat(prediction.predictedClass()).isEqualTo(ModelIntentClass.POLITICA);
            assertThat(prediction.confidence()).isEqualTo(0.81);
        });
    }

    @Test
    void keepsTheOrderOfTheResults() {
        Result product = new Result("producto", probabilities(0.1, 0.7, 0.1, 0.05, 0.05));

        Validated validated = validator.validate(new Answer("1", List.of(policy(), product)), 2);

        assertThat(validated.predictions()).extracting(MlIntentResponseValidator.Prediction::predictedClass)
                .containsExactly(ModelIntentClass.POLITICA, ModelIntentClass.PRODUCTO);
    }

    @Test
    void acceptsATieBetweenTheMostProbableClasses() {
        Result tie = new Result("pedido", probabilities(0.1, 0.1, 0.4, 0.4, 0.0));

        assertThat(validator.validate(new Answer("1", List.of(tie)), 1).predictions()).hasSize(1);
    }

    @Test
    void acceptsASumThatJsonRoundingMovedBySmallAmounts() {
        Result rounded = new Result("politica", probabilities(0.8101, 0.05, 0.08, 0.04, 0.02));

        assertThat(validator.validate(new Answer("1", List.of(rounded)), 1).predictions()).hasSize(1);
    }

    @Test
    void rejectsAMissingBody() {
        assertInvalid(null, 1);
    }

    @Test
    void rejectsABlankOrMissingModelVersion() {
        assertInvalid(new Answer(null, List.of(policy())), 1);
        assertInvalid(new Answer("  ", List.of(policy())), 1);
    }

    @Test
    void rejectsMissingResultsOrAWrongNumberOfThem() {
        assertInvalid(new Answer("1", null), 1);
        assertInvalid(new Answer("1", List.of()), 1);
        assertInvalid(new Answer("1", List.of(policy(), policy())), 1);
        assertInvalid(new Answer("1", List.of(policy())), 2);
    }

    @Test
    void rejectsAnEmptyResult() {
        assertInvalid(new Answer("1", java.util.Collections.singletonList(null)), 1);
    }

    @Test
    void rejectsAClassTheContractDoesNotHave() {
        assertInvalid(new Answer("1", List.of(new Result("sexta", probabilities(0.8, 0.05, 0.08, 0.04, 0.03)))), 1);
        assertInvalid(new Answer("1", List.of(new Result(null, probabilities(0.8, 0.05, 0.08, 0.04, 0.03)))), 1);
        assertInvalid(new Answer("1", List.of(new Result("POLITICA", probabilities(0.8, 0.05, 0.08, 0.04, 0.03)))),
                1);
    }

    @Test
    void rejectsProbabilitiesThatAreNotExactlyTheFiveClasses() {
        Map<String, Double> four = probabilities(0.8, 0.1, 0.05, 0.05, 0.0);
        four.remove("charla");
        Map<String, Double> six = probabilities(0.8, 0.05, 0.05, 0.05, 0.05);
        six.put("sexta", 0.0);
        Map<String, Double> renamed = probabilities(0.8, 0.05, 0.05, 0.05, 0.05);
        renamed.remove("charla");
        renamed.put("otra", 0.05);

        assertInvalid(new Answer("1", List.of(new Result("politica", null))), 1);
        assertInvalid(new Answer("1", List.of(new Result("politica", four))), 1);
        assertInvalid(new Answer("1", List.of(new Result("politica", six))), 1);
        assertInvalid(new Answer("1", List.of(new Result("politica", renamed))), 1);
    }

    @Test
    void rejectsAProbabilityThatIsNotFiniteOrOutOfRange() {
        assertInvalid(new Answer("1", List.of(
                new Result("politica", probabilities(Double.NaN, 0.1, 0.1, 0.1, 0.1)))), 1);
        assertInvalid(new Answer("1", List.of(
                new Result("politica", probabilities(Double.POSITIVE_INFINITY, 0.0, 0.0, 0.0, 0.0)))), 1);
        assertInvalid(new Answer("1", List.of(
                new Result("politica", probabilities(1.2, -0.2, 0.0, 0.0, 0.0)))), 1);
        Map<String, Double> withNull = probabilities(0.8, 0.05, 0.05, 0.05, 0.05);
        withNull.put("charla", null);
        assertInvalid(new Answer("1", List.of(new Result("politica", withNull))), 1);
    }

    @Test
    void rejectsProbabilitiesThatDoNotAddUpToOne() {
        assertInvalid(new Answer("1", List.of(
                new Result("politica", probabilities(0.5, 0.1, 0.1, 0.1, 0.1)))), 1);
        assertInvalid(new Answer("1", List.of(
                new Result("politica", probabilities(0.9, 0.1, 0.1, 0.1, 0.1)))), 1);
    }

    @Test
    void rejectsAClassThatIsNotTheMostProbableOne() {
        assertInvalid(new Answer("1", List.of(
                new Result("producto", probabilities(0.81, 0.05, 0.08, 0.04, 0.02)))), 1);
    }

    @Test
    void theMessageNamesTheRuleAndNeverTheAnswer() {
        assertThatThrownBy(() -> validator.validate(new Answer("1", List.of(
                new Result("secret-class", probabilities(0.8, 0.05, 0.08, 0.04, 0.03)))), 1))
                .hasMessageNotContaining("secret-class");
    }
}

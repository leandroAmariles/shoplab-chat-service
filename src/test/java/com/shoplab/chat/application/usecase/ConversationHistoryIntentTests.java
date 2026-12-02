package com.shoplab.chat.application.usecase;

import static com.shoplab.chat.support.SmallTalkTestSupport.smallTalk;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.config.MemoryProperties;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.HistorySelection;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What the history tells the intent routing (specs/LAB-36): the last real question, whether a message is a short
 * follow-up and the search text that a change of subject does not pollute with the earlier question.
 */
class ConversationHistoryIntentTests {

    private static final String POLICY_QUESTION = "¿cuál es el plazo para devolver un producto?";
    private static final String PRODUCT_QUESTION = "busco zapatillas para lluvia";

    private final ConversationHistory history = new ConversationHistory(mock(ConversationMemoryPort.class),
            new HistoryWindow(), new FollowUpQuery(), new MemoryProperties(null, null, 1),
            mock(ChatMetricsPort.class), smallTalk());

    private static HistorySelection selection(String... questions) {
        return new HistorySelection(Arrays.stream(questions)
                .map(question -> new ConversationTurn(question, "una respuesta")).toList(), false);
    }

    @Test
    void aChangeOfIntentSearchesWithTheMessageAloneInsteadOfTheEarlierQuestion() {
        String text = history.searchText(PRODUCT_QUESTION, selection(POLICY_QUESTION), false);

        assertThat(text).isEqualTo(PRODUCT_QUESTION);
    }

    @Test
    void withoutAChangeOfIntentTheEarlierQuestionStillGoesFirst() {
        String text = history.searchText("¿y si es internacional?", selection(POLICY_QUESTION), true);

        assertThat(text).isEqualTo(POLICY_QUESTION + "\n¿y si es internacional?");
    }

    @Test
    void theTwoArgumentSearchTextIsTheOneOfBeforeLab36() {
        assertThat(history.searchText("¿y más baratas?", selection(PRODUCT_QUESTION)))
                .isEqualTo(PRODUCT_QUESTION + "\n¿y más baratas?");
    }

    @Test
    void theLastRealQuestionSkipsTheCourtesiesAfterIt() {
        assertThat(history.lastTopicalQuestion(selection(PRODUCT_QUESTION, "gracias", "hola")))
                .contains(PRODUCT_QUESTION);
    }

    @Test
    void aHistoryOfOnlyCourtesiesHasNoLastRealQuestion() {
        assertThat(history.lastTopicalQuestion(selection("hola", "gracias"))).isEmpty();
        assertThat(history.lastTopicalQuestion(HistorySelection.empty())).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"¿y más baratas?", "¿y en stock?", "y para tarjetas?", "Pero ¿hay en azul?"})
    void aShortMessageThatOpensAsAContinuationIsAFollowUpWhenThereIsAnEarlierQuestion(String message) {
        assertThat(history.isShortFollowUp(message, selection(PRODUCT_QUESTION))).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"busco zapatillas por menos de 200", "¿cuál es el plazo para devolver un producto?",
        "y quiero saber todo sobre las condiciones de envío para pedidos internacionales de gran tamaño"})
    void aSelfContainedOrLongMessageIsNotAFollowUp(String message) {
        assertThat(history.isShortFollowUp(message, selection(PRODUCT_QUESTION))).isFalse();
    }

    @Test
    void withoutAnEarlierRealQuestionNothingIsAFollowUp() {
        assertThat(history.isShortFollowUp("¿y en stock?", HistorySelection.empty())).isFalse();
        assertThat(history.isShortFollowUp("¿y en stock?", selection("hola"))).isFalse();
        assertThat(history.isShortFollowUp(null, selection(PRODUCT_QUESTION))).isFalse();
    }
}

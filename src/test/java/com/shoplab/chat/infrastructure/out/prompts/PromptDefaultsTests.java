package com.shoplab.chat.infrastructure.out.prompts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shoplab.chat.application.usecase.PromptValidator;
import com.shoplab.chat.domain.model.ResolvedPrompt;
import com.shoplab.chat.domain.model.enums.PromptName;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The default texts are pinned by hash, so that changing one is always deliberate. The first four are the ones the chat
 * had before LAB-85 (FR-028); the two of products come from LAB-144.
 */
class PromptDefaultsTests {

    private static final Map<PromptName, String> PINNED_SHA256 = Map.of(
            PromptName.CHAT_SYSTEM, "5c3f999d23aa1ffac66ab8f9877022230d2b0863f119142b45ff452f69dd345d",
            PromptName.SMALL_TALK, "cac17ad10eb782c478b8a5a79b946a42ab46f38709bca27145062ce9a81a4b8d",
            PromptName.CONTEXT, "9239e2e217b2c605835e9fcfda9fb2ef8239ae67845cb2eb56a0d01aeea18752",
            PromptName.EMPTY_CONTEXT, "0c0641448594adbc312b27d01ecaa465e1094759f9f19633b69da9159ecaaba5",
            PromptName.CHAT_SYSTEM_PRODUCTS,
            "4de2a60c1e5a20ce83f0c7d03ea11f59d182740c5c5be413b559400fd26047b5",
            PromptName.CONTEXT_PRODUCTS,
            "b83c1b93bad5b90313a6ce6acb07406d5f19172807364c01e246e28b834d3584");

    private final PromptDefaults defaults = new PromptDefaults(new PromptValidator(20_000));

    @Test
    void theDefaultTextsAreByteForByteThePinnedOnes() throws Exception {
        for (PromptName name : PromptName.values()) {
            byte[] bytes = defaults.get(name).text().getBytes(StandardCharsets.UTF_8);

            assertThat(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))
                    .as(name.langfuseName())
                    .isEqualTo(PINNED_SHA256.get(name));
        }
    }

    /** Instructions that only asked to cite made the model answer with the numbers alone (LAB-144). */
    @Test
    void theProductInstructionsAskForSentencesAndRejectAnswersOfOnlyNumbers() {
        assertThat(defaults.get(PromptName.CHAT_SYSTEM_PRODUCTS).text())
                .contains("frases completas", "un número nunca es una respuesta por sí solo")
                .contains("No menciones el contexto ni los fragmentos");
        assertThat(defaults.get(PromptName.CONTEXT_PRODUCTS).text())
                .contains("en frases completas", "ni respondas solo con números", "entre corchetes");
    }

    /** A question about the policies can retrieve only products: the model must not answer it with them (LAB-144). */
    @Test
    void theProductInstructionsDeclineQuestionsAboutThePolicies() {
        assertThat(defaults.get(PromptName.CONTEXT_PRODUCTS).text())
                .contains("devoluciones, cambios, reembolsos, pagos, envíos o su pedido", "no describas productos");
    }

    @Test
    void everyDefaultIsMarkedAsDefaultAndHasItsMarkers() {
        for (PromptName name : PromptName.values()) {
            ResolvedPrompt prompt = defaults.get(name);

            assertThat(prompt.reference().isDefault()).isTrue();
            assertThat(prompt.reference().name()).isEqualTo(name);
            name.requiredPlaceholders().forEach(marker -> assertThat(prompt.text()).contains(marker));
        }
    }

    @Test
    void theApplicationDoesNotStartWithAnInvalidDefault() {
        // A validator that rejects every text stands for a default that was edited into something unusable.
        PromptValidator impossible = new PromptValidator(1);

        assertThatThrownBy(() -> new PromptDefaults(impossible))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("prompts/chat-system.txt")
                .hasMessageContaining("too-long");
    }
}

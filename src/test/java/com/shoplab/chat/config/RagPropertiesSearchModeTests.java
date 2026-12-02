package com.shoplab.chat.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.domain.model.enums.SearchMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.annotation.UserConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** The retrieval strategy of the chat is configuration: vector by default, hybrid on request (specs/LAB-35). */
class RagPropertiesSearchModeTests {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(context -> { })
            .withConfiguration(UserConfigurations.of(ChatConfig.class));

    @Test
    void theSearchModeIsVectorWhenNothingIsConfigured() {
        assertThat(new RagProperties(null, null, null, null, null, null).searchMode()).isEqualTo(SearchMode.VECTOR);
        runner.run(context -> assertThat(context.getBean(RagProperties.class).searchMode())
                .isEqualTo(SearchMode.VECTOR));
    }

    @Test
    void theFiveArgumentConstructorKeepsTheVectorMode() {
        assertThat(new RagProperties(null, null, null, null, null).searchMode()).isEqualTo(SearchMode.VECTOR);
    }

    @ParameterizedTest
    @ValueSource(strings = {"hybrid", "HYBRID", "Hybrid"})
    void hybridIsAcceptedInAnyCapitalization(String value) {
        runner.withPropertyValues("shoplab.chat.rag.search-mode=" + value).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(RagProperties.class).searchMode()).isEqualTo(SearchMode.HYBRID);
        });
    }

    @Test
    void anUnknownModeStopsTheStartUp() {
        runner.withPropertyValues("shoplab.chat.rag.search-mode=semantic").run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining("shoplab.chat.rag.search-mode");
        });
    }

    @Test
    void theModeHasTheValuesTheRetrievalServiceAndTheReportsExpect() {
        assertThat(SearchMode.HYBRID.externalValue()).isEqualTo("HYBRID");
        assertThat(SearchMode.VECTOR.reportValue()).isEqualTo("vector");
    }
}

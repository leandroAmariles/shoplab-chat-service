package com.shoplab.chat.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shoplab.chat.ChatServiceApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;

/**
 * An invalid {@code shoplab.persistence.mode} stops the real application before any bean is created, and the failure
 * says what is wrong. It needs no database; every connection points at a port where nobody listens, given as command
 * line arguments so that nothing overrides them.
 */
class PersistenceModeStartupTests {

    private static void start(String mode) {
        new SpringApplicationBuilder(ChatServiceApplication.class)
                .web(WebApplicationType.NONE)
                .run("--shoplab.persistence.mode=" + mode,
                        "--spring.r2dbc.url=r2dbc:postgresql://localhost:1/chat",
                        "--spring.datasource.url=jdbc:postgresql://localhost:1/chat");
    }

    @Test
    void anInvalidModeStopsTheStartWithAMessageThatNamesTheProperty() {
        assertThatThrownBy(() -> start("otro"))
                .satisfies(error -> {
                    StringBuilder chain = new StringBuilder();
                    for (Throwable cause = error; cause != null; cause = cause.getCause()) {
                        chain.append(cause.getMessage()).append('\n');
                    }
                    assertThat(chain.toString())
                            .contains("shoplab.persistence.mode must be 'jdbc' or 'r2dbc'", "'otro'")
                            .doesNotContain("ConversationMemoryPort");
                });
    }

    @Test
    void aBlankModeIsInvalidToo() {
        assertThatThrownBy(() -> start(""))
                .hasStackTraceContaining("shoplab.persistence.mode must be");
    }
}

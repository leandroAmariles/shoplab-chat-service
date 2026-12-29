package com.shoplab.chat.infrastructure.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.infrastructure.out.persistence.r2dbc.R2dbcConversationMemoryAdapter;
import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.ConnectionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The battery of the memory port with {@code shoplab.persistence.mode=r2dbc}. */
class R2dbcModeConversationMemoryPortTests extends ConversationMemoryPortContractTests {

    @DynamicPropertySource
    static void mode(DynamicPropertyRegistry registry) {
        registry.add("shoplab.persistence.mode", () -> "r2dbc");
    }

    @Override
    protected ConversationMemoryPort unreachable() {
        ConnectionFactory nothing = ConnectionFactories.get("r2dbc:postgresql://nobody:nothing@localhost:1/none");
        return new R2dbcConversationMemoryAdapter(DatabaseClient.create(nothing), nothing);
    }

    @Test
    void theR2dbcAdapterIsTheOneInUse() {
        assertThat(memory).isInstanceOf(R2dbcConversationMemoryAdapter.class);
    }
}

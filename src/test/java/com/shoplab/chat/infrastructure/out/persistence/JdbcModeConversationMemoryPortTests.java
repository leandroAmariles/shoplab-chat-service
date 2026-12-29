package com.shoplab.chat.infrastructure.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.infrastructure.out.persistence.jdbc.JdbcConversationMemoryAdapter;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The battery of the memory port with {@code shoplab.persistence.mode=jdbc}. */
class JdbcModeConversationMemoryPortTests extends ConversationMemoryPortContractTests {

    @DynamicPropertySource
    static void mode(DynamicPropertyRegistry registry) {
        registry.add("shoplab.persistence.mode", () -> "jdbc");
    }

    @Override
    protected ConversationMemoryPort unreachable() {
        return new JdbcConversationMemoryAdapter(new JdbcTemplate(
                new DriverManagerDataSource("jdbc:postgresql://localhost:1/none", "nobody", "nothing")));
    }

    @Test
    void theJdbcAdapterIsTheOneInUse() {
        assertThat(memory).isInstanceOf(JdbcConversationMemoryAdapter.class);
    }
}

package com.shoplab.chat.infrastructure.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.port.out.FeedbackStorePort;
import com.shoplab.chat.infrastructure.out.persistence.jdbc.JdbcFeedbackAdapter;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/** The battery of the feedback port with {@code shoplab.persistence.mode=jdbc}. */
class JdbcModeFeedbackStorePortTests extends FeedbackStorePortContractTests {

    @DynamicPropertySource
    static void mode(DynamicPropertyRegistry registry) {
        registry.add("shoplab.persistence.mode", () -> "jdbc");
    }

    @Override
    protected FeedbackStorePort unreachable() {
        DriverManagerDataSource nothing =
                new DriverManagerDataSource("jdbc:postgresql://localhost:1/none", "nobody", "nothing");
        return new JdbcFeedbackAdapter(new JdbcTemplate(nothing),
                new TransactionTemplate(new DataSourceTransactionManager(nothing)));
    }

    @Test
    void theJdbcAdapterIsTheOneInUse() {
        assertThat(feedback).isInstanceOf(JdbcFeedbackAdapter.class);
    }
}

package com.shoplab.chat.infrastructure.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.shoplab.chat.application.port.in.ListFeedbackQuery;
import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.application.port.out.FeedbackStorePort;
import com.shoplab.chat.domain.model.ConversationId;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.FeedbackItem;
import com.shoplab.chat.domain.model.FeedbackListing;
import com.shoplab.chat.domain.model.SubmitFeedbackCommand;
import com.shoplab.chat.domain.model.enums.FeedbackRating;
import com.shoplab.chat.infrastructure.out.persistence.jdbc.JdbcConversationMemoryAdapter;
import com.shoplab.chat.infrastructure.out.persistence.jdbc.JdbcFeedbackAdapter;
import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import com.shoplab.chat.support.SqlFixtures;
import com.shoplab.chat.support.TestDatabase;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/** What one adapter writes, the other reads identically, in both directions (LAB-137, FR-008). */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class CrossModeTests extends ReactivePersistenceIntegrationTestBase {

    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    @Autowired
    private ConversationMemoryPort r2dbcMemory;

    @Autowired
    private FeedbackStorePort r2dbcFeedback;

    @Autowired
    private SqlFixtures sql;

    private final ConversationId conversation = new ConversationId(UUID.randomUUID().toString());

    @DynamicPropertySource
    static void mode(DynamicPropertyRegistry registry) {
        registry.add("shoplab.persistence.mode", () -> "r2dbc");
    }

    @AfterEach
    void removeTestTurns() {
        sql.update("DELETE FROM chat.conversation_turn WHERE conversation_id = $1",
                UUID.fromString(conversation.value()));
    }

    private static DriverManagerDataSource dataSource() {
        return new DriverManagerDataSource(TestDatabase.instance().getJdbcUrl(),
                TestDatabase.instance().getUsername(), TestDatabase.instance().getPassword());
    }

    @Test
    void turnsAndFeedbackWrittenWithJdbcAreReadWithR2dbc() {
        DriverManagerDataSource dataSource = dataSource();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        verifyWrittenByOneReadByTheOther(new JdbcConversationMemoryAdapter(jdbc),
                new JdbcFeedbackAdapter(jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource))),
                r2dbcMemory, r2dbcFeedback);
    }

    @Test
    void turnsAndFeedbackWrittenWithR2dbcAreReadWithJdbc() {
        DriverManagerDataSource dataSource = dataSource();
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        verifyWrittenByOneReadByTheOther(r2dbcMemory, r2dbcFeedback, new JdbcConversationMemoryAdapter(jdbc),
                new JdbcFeedbackAdapter(jdbc, new TransactionTemplate(new DataSourceTransactionManager(dataSource))));
    }

    private void verifyWrittenByOneReadByTheOther(ConversationMemoryPort writer, FeedbackStorePort writerFeedback,
            ConversationMemoryPort reader, FeedbackStorePort readerFeedback) {
        ConversationTurn full = new ConversationTurn("¿Ñandú?", "Sí [1].", List.of("a", "b,\"c\""),
                "4bf92f3577b34da6a3ce929d0e0e4736");
        ConversationTurn bare = new ConversationTurn("second", "answer", List.of(), null);
        String fullId = writer.saveTurn(conversation, full).block(TIMEOUT);
        String bareId = writer.saveTurn(conversation, bare).block(TIMEOUT);

        assertThat(reader.recent(conversation, 5).block(TIMEOUT)).containsExactly(
                new ConversationTurn(full.question(), full.answer()),
                new ConversationTurn(bare.question(), bare.answer()));

        writerFeedback.upsert(new SubmitFeedbackCommand(fullId, FeedbackRating.DOWN, "comentario")).block(TIMEOUT);
        writerFeedback.upsert(new SubmitFeedbackCommand(bareId, FeedbackRating.DOWN, null)).block(TIMEOUT);
        FeedbackItem promoted = writerFeedback.promote(fullId, "G121", "{\"id\": \"G121\"}").block(TIMEOUT);

        ListFeedbackQuery query = new ListFeedbackQuery(FeedbackRating.DOWN, null, 100);
        FeedbackListing read = readerFeedback.list(query, 120).block(TIMEOUT);
        assertThat(read).isEqualTo(writerFeedback.list(query, 120).block(TIMEOUT));
        assertThat(read.items()).contains(promoted);
        assertThat(read.items().get(0).deliveredDocuments()).isEmpty();
        assertThat(read.items().get(1).deliveredDocuments()).containsExactlyElementsOf(full.deliveredDocuments());
        assertThat(promoted.createdAt()).isCloseTo(Instant.now(), within(1, ChronoUnit.MINUTES));
    }
}

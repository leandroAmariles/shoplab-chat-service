package com.shoplab.chat.blockhound;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.application.port.out.FeedbackStorePort;
import com.shoplab.chat.application.port.in.ListFeedbackQuery;
import com.shoplab.chat.domain.model.ConversationId;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.SubmitFeedbackCommand;
import com.shoplab.chat.domain.model.enums.FeedbackRating;
import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import com.shoplab.chat.support.SqlFixtures;
import com.shoplab.chat.support.TestDatabase;
import java.sql.Connection;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.testcontainers.postgresql.PostgreSQLContainer;
import reactor.blockhound.BlockingOperationError;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

/**
 * BlockHound watches the whole suite and has no permission for JDBC: a JDBC call on a non-blocking thread fails the
 * test that makes it, while the reactive adapters, the default path, pass untouched (LAB-137, US5).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class PersistenceNonBlockingTests extends ReactivePersistenceIntegrationTestBase {

    private static final Duration DEADLINE = Duration.ofSeconds(10);

    @Autowired
    private ConversationMemoryPort memory;

    @Autowired
    private FeedbackStorePort feedback;

    @Autowired
    private SqlFixtures sql;

    private final ConversationId conversation = new ConversationId(UUID.randomUUID().toString());

    @AfterEach
    void removeTestTurns() {
        sql.update("DELETE FROM chat.conversation_turn WHERE conversation_id = $1",
                UUID.fromString(conversation.value()));
    }

    @Test
    void theReactiveAdaptersSaveAndReadOnANonBlockingThread() {
        Mono<?> flow = memory.saveTurn(conversation, new ConversationTurn("one", "uno"))
                .flatMap(turnId -> feedback.upsert(new SubmitFeedbackCommand(turnId, FeedbackRating.DOWN, null))
                        .then(feedback.promote(turnId, "G121", "{}")))
                .then(memory.recent(conversation, 5))
                .then(feedback.list(new ListFeedbackQuery(FeedbackRating.DOWN, null, 5), 120))
                .subscribeOn(Schedulers.parallel());

        StepVerifier.create(flow).expectNextCount(1).expectComplete().verify(DEADLINE);
    }

    @Test
    void aJdbcCallMadeOnANonBlockingThreadFails() {
        PostgreSQLContainer postgres = TestDatabase.instance();

        StepVerifier.create(Mono.fromCallable(() -> {
                    try (Connection connection = DriverManager.getConnection(
                            postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())) {
                        return connection.isValid(1);
                    }
                }).subscribeOn(Schedulers.parallel()))
                .expectErrorSatisfies(error -> {
                    Throwable cause = error;
                    while (cause != null && !(cause instanceof BlockingOperationError)) {
                        cause = cause.getCause();
                    }
                    assertThat(cause).isNotNull();
                })
                .verify(DEADLINE);
    }
}

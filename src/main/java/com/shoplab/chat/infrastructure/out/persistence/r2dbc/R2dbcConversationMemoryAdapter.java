package com.shoplab.chat.infrastructure.out.persistence.r2dbc;

import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.domain.exception.ConversationMemoryException;
import com.shoplab.chat.domain.model.ConversationId;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.enums.MemoryOperation;
import io.r2dbc.postgresql.api.PostgresqlConnection;
import io.r2dbc.spi.Connection;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.R2dbcException;
import io.r2dbc.spi.Wrapped;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.DependsOn;
import org.springframework.dao.DataAccessException;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Keeps the turns in {@code chat.conversation_turn} over R2DBC (ADR-0041); neither the texts nor the conversation id
 * appear in an error or a log.
 *
 * <p>Cancelling a subscription does not stop the statement in PostgreSQL, so the read of the history also sends a
 * cancel request and then throws the connection away: the request is applied asynchronously by the server, and a
 * reused connection could have its next statement cancelled by it (LAB-137, research D-3). The insert of a turn is
 * one statement of an answer that is already complete, and is never cancelled.
 */
@Component
@DependsOn("moduleSchemaMigrator")
@ConditionalOnProperty(prefix = "shoplab.persistence", name = "mode", havingValue = "r2dbc", matchIfMissing = true)
public class R2dbcConversationMemoryAdapter implements ConversationMemoryPort {

    private static final String RECENT = """
            SELECT question, answer FROM chat.conversation_turn
            WHERE conversation_id = $1
            ORDER BY id DESC
            LIMIT $2
            """;
    private static final String INSERT = """
            INSERT INTO chat.conversation_turn (conversation_id, question, answer, delivered_documents, trace_id)
            VALUES ($1, $2, $3, $4, $5)
            RETURNING turn_id
            """;

    private final DatabaseClient client;
    private final ConnectionFactory connectionFactory;

    public R2dbcConversationMemoryAdapter(DatabaseClient client, ConnectionFactory connectionFactory) {
        this.client = client;
        this.connectionFactory = connectionFactory;
    }

    @Override
    public Mono<List<ConversationTurn>> recent(ConversationId id, int limit) {
        if (limit <= 0) {
            return Mono.just(List.of());
        }
        return Mono.defer(() -> read(UUID.fromString(id.value()), limit))
                .onErrorMap(R2dbcConversationMemoryAdapter::isDatabaseFailure,
                        error -> new ConversationMemoryException(MemoryOperation.READ, error));
    }

    @Override
    public Mono<String> saveTurn(ConversationId id, ConversationTurn turn) {
        return Mono.defer(() -> insert(UUID.fromString(id.value()), turn))
                .onErrorMap(R2dbcConversationMemoryAdapter::isDatabaseFailure,
                        error -> new ConversationMemoryException(MemoryOperation.WRITE, error));
    }

    private Mono<String> insert(UUID conversationId, ConversationTurn turn) {
        DatabaseClient.GenericExecuteSpec insert = client.sql(INSERT)
                .bind(0, conversationId)
                .bind(1, turn.question())
                .bind(2, turn.answer())
                .bind(3, turn.deliveredDocuments().toArray(String[]::new));
        insert = turn.traceId() == null ? insert.bindNull(4, String.class) : insert.bind(4, turn.traceId());
        return insert.map(row -> row.get("turn_id", UUID.class).toString()).one();
    }

    /**
     * Uses the pool connection directly, not {@code DatabaseClient}: cancelling needs the connection that runs the
     * statement. The statement still goes through the wrappers of the pool, so it is observed like any other.
     */
    private Mono<List<ConversationTurn>> read(UUID conversationId, int limit) {
        AtomicBoolean finished = new AtomicBoolean();
        return Mono.usingWhen(
                Mono.from(connectionFactory.create()),
                connection -> select(connection, conversationId, limit).doOnTerminate(() -> finished.set(true)),
                Connection::close,
                (connection, error) -> connection.close(),
                connection -> finished.get() ? Mono.from(connection.close()) : discard(connection));
    }

    private static Mono<List<ConversationTurn>> select(Connection connection, UUID conversationId, int limit) {
        return Flux.from(connection.createStatement(RECENT).bind(0, conversationId).bind(1, limit).execute())
                .concatMap(result -> result.map((row, metadata) -> new ConversationTurn(
                        row.get("question", String.class), row.get("answer", String.class))))
                .collectList()
                .map(newestFirst -> {
                    List<ConversationTurn> oldestFirst = new ArrayList<>(newestFirst);
                    Collections.reverse(oldestFirst);
                    return List.copyOf(oldestFirst);
                });
    }

    /**
     * Stops the statement in the server and destroys the connection. The pool validates a connection that is closed,
     * finds it dead and drops it instead of keeping it. Every step runs even if the previous one fails.
     */
    private static Mono<Void> discard(Connection pooled) {
        Object physical = pooled;
        while (!(physical instanceof PostgresqlConnection) && physical instanceof Wrapped<?> wrapper) {
            physical = wrapper.unwrap();
        }
        Mono<Void> release = Mono.from(pooled.close()).onErrorComplete();
        if (physical instanceof PostgresqlConnection postgres) {
            return postgres.cancelRequest().onErrorComplete()
                    .then(Mono.from(postgres.close()).onErrorComplete())
                    .then(release);
        }
        return release;
    }

    private static boolean isDatabaseFailure(Throwable error) {
        return error instanceof R2dbcException || error instanceof DataAccessException;
    }
}

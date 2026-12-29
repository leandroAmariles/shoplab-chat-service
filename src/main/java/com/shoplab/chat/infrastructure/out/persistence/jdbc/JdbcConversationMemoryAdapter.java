package com.shoplab.chat.infrastructure.out.persistence.jdbc;

import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.domain.exception.ConversationMemoryException;
import com.shoplab.chat.domain.model.ConversationId;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.enums.MemoryOperation;
import com.shoplab.chat.shared.infrastructure.out.blocking.BlockingCalls;
import java.sql.Array;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.DependsOn;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Keeps the turns in {@code chat.conversation_turn}, which only this module reads and writes. Blocking JDBC runs
 * through {@link BlockingCalls}; neither the texts nor the conversation id appear in an error or a log.
 */
@Component
@DependsOn("moduleSchemaMigrator")
@ConditionalOnProperty(prefix = "shoplab.persistence", name = "mode", havingValue = "jdbc")
public class JdbcConversationMemoryAdapter implements ConversationMemoryPort {

    private static final String RECENT = """
            SELECT question, answer FROM chat.conversation_turn
            WHERE conversation_id = ?
            ORDER BY id DESC
            LIMIT ?
            """;
    private static final String INSERT = """
            INSERT INTO chat.conversation_turn (conversation_id, question, answer, delivered_documents, trace_id)
            VALUES (?, ?, ?, ?, ?)
            RETURNING turn_id
            """;

    private final JdbcTemplate jdbc;

    public JdbcConversationMemoryAdapter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Mono<List<ConversationTurn>> recent(ConversationId id, int limit) {
        return BlockingCalls.call(() -> read(id, limit))
                .onErrorMap(DataAccessException.class, error -> new ConversationMemoryException(
                        MemoryOperation.READ, error));
    }

    @Override
    public Mono<String> saveTurn(ConversationId id, ConversationTurn turn) {
        return BlockingCalls.call(() -> insertTurn(id, turn))
                .onErrorMap(DataAccessException.class, error -> new ConversationMemoryException(
                        MemoryOperation.WRITE, error));
    }

    private String insertTurn(ConversationId id, ConversationTurn turn) {
        String[] docs = turn.deliveredDocuments().toArray(String[]::new);
        return jdbc.execute(connection -> {
            PreparedStatement statement = connection.prepareStatement(INSERT);
            statement.setObject(1, UUID.fromString(id.value()));
            statement.setString(2, turn.question());
            statement.setString(3, turn.answer());
            Array sqlArray = connection.createArrayOf("text", docs);
            statement.setArray(4, sqlArray);
            statement.setString(5, turn.traceId());
            return statement;
        }, (PreparedStatement statement) -> {
            try (var rows = statement.executeQuery()) {
                rows.next();
                return rows.getObject("turn_id", UUID.class).toString();
            }
        });
    }

    private List<ConversationTurn> read(ConversationId id, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        List<ConversationTurn> newestFirst = new ArrayList<>(jdbc.query(RECENT,
                (row, index) -> new ConversationTurn(row.getString("question"), row.getString("answer")),
                UUID.fromString(id.value()), limit));
        Collections.reverse(newestFirst);
        return List.copyOf(newestFirst);
    }
}

package com.shoplab.chat.infrastructure.out.persistence.r2dbc;

import com.shoplab.chat.application.port.in.ListFeedbackQuery;
import com.shoplab.chat.application.port.out.FeedbackStorePort;
import com.shoplab.chat.domain.exception.ConversationMemoryException;
import com.shoplab.chat.domain.exception.FeedbackAlreadyPromotedException;
import com.shoplab.chat.domain.exception.FeedbackNotNegativeException;
import com.shoplab.chat.domain.exception.FeedbackTurnNotFoundException;
import com.shoplab.chat.domain.model.FeedbackItem;
import com.shoplab.chat.domain.model.FeedbackListing;
import com.shoplab.chat.domain.model.FeedbackRecord;
import com.shoplab.chat.domain.model.SubmitFeedbackCommand;
import com.shoplab.chat.domain.model.enums.FeedbackRating;
import com.shoplab.chat.domain.model.enums.MemoryOperation;
import com.shoplab.chat.infrastructure.out.persistence.FeedbackListingSupport;
import io.r2dbc.spi.R2dbcException;
import io.r2dbc.spi.Readable;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.DependsOn;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.ReactiveTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;

/**
 * Persists and queries customer feedback in {@code chat.feedback} joined with {@code chat.conversation_turn} over
 * R2DBC (ADR-0041), with the statements and row locks of the JDBC adapter. Errors are translated outside the
 * transaction, so the rollback happens first.
 */
@Component
@DependsOn("moduleSchemaMigrator")
@ConditionalOnProperty(prefix = "shoplab.persistence", name = "mode", havingValue = "r2dbc", matchIfMissing = true)
public class R2dbcFeedbackAdapter implements FeedbackStorePort {

    private static final String LOCK_TURN_FOR_UPSERT = """
            SELECT t.id AS turn_ref, f.promoted_case_id
            FROM chat.conversation_turn t
            LEFT JOIN chat.feedback f ON f.turn_ref = t.id
            WHERE t.turn_id = $1
            FOR UPDATE OF t
            """;

    private static final String UPSERT_FEEDBACK = """
            INSERT INTO chat.feedback (turn_ref, rating, comment, created_at, updated_at)
            VALUES ($1, $2, $3, now(), now())
            ON CONFLICT (turn_ref) DO UPDATE
            SET rating = EXCLUDED.rating,
                comment = EXCLUDED.comment,
                updated_at = now()
            WHERE chat.feedback.promoted_case_id IS NULL
            RETURNING rating, comment, created_at, updated_at, promoted_case_id, promoted_at
            """;

    private static final String COUNTS_BY_RATING = """
            SELECT count(*) FILTER (WHERE promoted_case_id IS NULL) AS pending_count,
                   count(*) FILTER (WHERE promoted_case_id IS NOT NULL) AS promoted_count
            FROM chat.feedback
            WHERE rating = $1
            """;

    private static final String MAX_PROMOTED_CASE_NUMBER = """
            SELECT COALESCE(MAX(CAST(SUBSTRING(promoted_case_id FROM 2) AS integer)), 0) AS max_case
            FROM chat.feedback
            WHERE promoted_case_id IS NOT NULL
            """;

    private static final String SELECT_FEEDBACK_ITEMS_BASE = """
            SELECT t.turn_id, t.conversation_id, t.question, t.answer, t.delivered_documents, t.trace_id,
                   f.rating, f.comment, f.created_at, f.updated_at,
                   f.promoted_case_id, f.promoted_case_jsonl, f.promoted_at
            FROM chat.feedback f
            JOIN chat.conversation_turn t ON t.id = f.turn_ref
            WHERE f.rating = $1
            """;

    private static final String ORDER_AND_LIMIT = " ORDER BY f.created_at DESC, f.id DESC LIMIT $2";

    private static final String LOCK_FEEDBACK_FOR_PROMOTE = """
            SELECT f.id, f.rating, f.promoted_case_id
            FROM chat.conversation_turn t
            JOIN chat.feedback f ON f.turn_ref = t.id
            WHERE t.turn_id = $1
            FOR UPDATE OF f
            """;

    private static final String PROMOTE_FEEDBACK = """
            UPDATE chat.feedback
            SET promoted_case_id = $1,
                promoted_case_jsonl = $2,
                promoted_at = now(),
                updated_at = now()
            WHERE id = $3 AND promoted_case_id IS NULL
            """;

    private static final String SELECT_SINGLE_ITEM = SELECT_FEEDBACK_ITEMS_BASE.replace(
            "WHERE f.rating = $1", "WHERE t.turn_id = $1");

    private final DatabaseClient client;
    private final TransactionalOperator transaction;

    public R2dbcFeedbackAdapter(DatabaseClient client, ReactiveTransactionManager transactionManager) {
        this.client = client;
        this.transaction = TransactionalOperator.create(transactionManager);
    }

    @Override
    public Mono<FeedbackRecord> upsert(SubmitFeedbackCommand command) {
        return Mono.defer(() -> upsertSteps(command))
                .as(transaction::transactional)
                .onErrorMap(R2dbcFeedbackAdapter::isDatabaseFailure,
                        error -> new ConversationMemoryException(MemoryOperation.WRITE, error));
    }

    @Override
    public Mono<FeedbackListing> list(ListFeedbackQuery query, int baseGoldenCaseNumber) {
        return Mono.defer(() -> listSteps(query, baseGoldenCaseNumber))
                .onErrorMap(R2dbcFeedbackAdapter::isDatabaseFailure,
                        error -> new ConversationMemoryException(MemoryOperation.READ, error));
    }

    @Override
    public Mono<FeedbackItem> promote(String turnId, String caseId, String canonicalJsonl) {
        return Mono.defer(() -> promoteSteps(UUID.fromString(turnId), caseId, canonicalJsonl))
                .as(transaction::transactional)
                // The unique constraint of the case id is the last guard when two turns are promoted with it at once.
                .onErrorMap(DuplicateKeyException.class, error -> new FeedbackAlreadyPromotedException())
                .onErrorMap(R2dbcFeedbackAdapter::isDatabaseFailure,
                        error -> new ConversationMemoryException(MemoryOperation.WRITE, error));
    }

    private Mono<FeedbackRecord> upsertSteps(SubmitFeedbackCommand command) {
        return client.sql(LOCK_TURN_FOR_UPSERT)
                .bind(0, UUID.fromString(command.turnId()))
                .map(row -> new TurnLockRow(row.get("turn_ref", Long.class),
                        row.get("promoted_case_id", String.class)))
                .one()
                .switchIfEmpty(Mono.error(FeedbackTurnNotFoundException::new))
                .flatMap(row -> row.promotedCaseId() == null
                        ? write(row.turnRef(), command)
                        : Mono.error(new FeedbackAlreadyPromotedException()));
    }

    private Mono<FeedbackRecord> write(long turnRef, SubmitFeedbackCommand command) {
        DatabaseClient.GenericExecuteSpec upsert = client.sql(UPSERT_FEEDBACK)
                .bind(0, turnRef)
                .bind(1, command.rating().name());
        upsert = command.comment() == null ? upsert.bindNull(2, String.class) : upsert.bind(2, command.comment());
        return upsert.map(row -> new FeedbackRecord(
                        command.turnId(),
                        FeedbackRating.valueOf(row.get("rating", String.class)),
                        row.get("comment", String.class),
                        instant(row, "created_at"),
                        instant(row, "updated_at"),
                        row.get("promoted_case_id", String.class),
                        instant(row, "promoted_at")))
                .one()
                .switchIfEmpty(Mono.error(FeedbackAlreadyPromotedException::new));
    }

    private Mono<FeedbackListing> listSteps(ListFeedbackQuery query, int baseGoldenCaseNumber) {
        String rating = query.rating().name();
        Mono<CountsRow> counts = client.sql(COUNTS_BY_RATING)
                .bind(0, rating)
                .map(row -> new CountsRow(row.get("pending_count", Long.class).intValue(),
                        row.get("promoted_count", Long.class).intValue()))
                .one();
        Mono<Integer> maxPromoted = client.sql(MAX_PROMOTED_CASE_NUMBER)
                .map(row -> row.get("max_case", Integer.class))
                .one();
        Mono<List<FeedbackItem>> items = client.sql(listSql(query.promoted()))
                .bind(0, rating)
                .bind(1, query.limit())
                .map(R2dbcFeedbackAdapter::item)
                .all()
                .collectList();
        return counts.flatMap(count -> maxPromoted.flatMap(max -> items.map(found -> new FeedbackListing(
                FeedbackListingSupport.total(query.promoted(), count.pendingCount(), count.promotedCount()),
                count.pendingCount(),
                count.promotedCount(),
                FeedbackListingSupport.suggestedNextCaseId(baseGoldenCaseNumber, max),
                found))));
    }

    private Mono<FeedbackItem> promoteSteps(UUID turnId, String caseId, String canonicalJsonl) {
        return client.sql(LOCK_FEEDBACK_FOR_PROMOTE)
                .bind(0, turnId)
                .map(row -> new FeedbackLockRow(row.get("id", Long.class), row.get("rating", String.class),
                        row.get("promoted_case_id", String.class)))
                .one()
                .switchIfEmpty(Mono.error(FeedbackTurnNotFoundException::new))
                .flatMap(row -> promoteLocked(row, turnId, caseId, canonicalJsonl));
    }

    private Mono<FeedbackItem> promoteLocked(FeedbackLockRow row, UUID turnId, String caseId, String jsonl) {
        if (row.promotedCaseId() != null) {
            return Mono.error(new FeedbackAlreadyPromotedException());
        }
        if (!FeedbackRating.DOWN.name().equals(row.rating())) {
            return Mono.error(new FeedbackNotNegativeException());
        }
        return client.sql(PROMOTE_FEEDBACK)
                .bind(0, caseId)
                .bind(1, jsonl)
                .bind(2, row.id())
                .fetch()
                .rowsUpdated()
                .flatMap(updated -> updated == 0
                        ? Mono.error(new FeedbackAlreadyPromotedException())
                        : client.sql(SELECT_SINGLE_ITEM).bind(0, turnId).map(R2dbcFeedbackAdapter::item).one());
    }

    private static String listSql(Boolean promotedFilter) {
        if (promotedFilter == null) {
            return SELECT_FEEDBACK_ITEMS_BASE + ORDER_AND_LIMIT;
        }
        if (promotedFilter) {
            return SELECT_FEEDBACK_ITEMS_BASE + " AND f.promoted_case_id IS NOT NULL" + ORDER_AND_LIMIT;
        }
        return SELECT_FEEDBACK_ITEMS_BASE + " AND f.promoted_case_id IS NULL" + ORDER_AND_LIMIT;
    }

    private static FeedbackItem item(Readable row) {
        String[] documents = row.get("delivered_documents", String[].class);
        return new FeedbackItem(
                row.get("turn_id", UUID.class).toString(),
                row.get("conversation_id", UUID.class).toString(),
                row.get("question", String.class),
                row.get("answer", String.class),
                documents == null ? List.of() : List.of(documents),
                row.get("trace_id", String.class),
                FeedbackRating.valueOf(row.get("rating", String.class)),
                row.get("comment", String.class),
                instant(row, "created_at"),
                instant(row, "updated_at"),
                row.get("promoted_case_id", String.class),
                row.get("promoted_case_jsonl", String.class),
                instant(row, "promoted_at"));
    }

    private static Instant instant(Readable row, String column) {
        OffsetDateTime value = row.get(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static boolean isDatabaseFailure(Throwable error) {
        return error instanceof DataAccessException || error instanceof TransactionException
                || error instanceof R2dbcException;
    }

    private record TurnLockRow(long turnRef, String promotedCaseId) {
    }

    private record CountsRow(int pendingCount, int promotedCount) {
    }

    private record FeedbackLockRow(long id, String rating, String promotedCaseId) {
    }
}

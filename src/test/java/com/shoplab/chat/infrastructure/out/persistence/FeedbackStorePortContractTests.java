package com.shoplab.chat.infrastructure.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.port.in.ListFeedbackQuery;
import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.application.port.out.FeedbackStorePort;
import com.shoplab.chat.domain.exception.ConversationMemoryException;
import com.shoplab.chat.domain.exception.FeedbackAlreadyPromotedException;
import com.shoplab.chat.domain.exception.FeedbackNotNegativeException;
import com.shoplab.chat.domain.exception.FeedbackTurnNotFoundException;
import com.shoplab.chat.domain.model.ConversationId;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.FeedbackItem;
import com.shoplab.chat.domain.model.FeedbackListing;
import com.shoplab.chat.domain.model.FeedbackRecord;
import com.shoplab.chat.domain.model.SubmitFeedbackCommand;
import com.shoplab.chat.domain.model.enums.FeedbackRating;
import com.shoplab.chat.domain.model.enums.MemoryOperation;
import com.shoplab.chat.support.DatabaseLocks;
import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import com.shoplab.chat.support.SqlFixtures;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

/**
 * What {@link FeedbackStorePort} promises whatever adapter is behind it (contracts/persistence-contract.md,
 * LAB-137), including what happens when two requests arrive at once: a second transaction holds the rows until both
 * requests wait for them, so they always compete. One subclass per persistence mode runs it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
abstract class FeedbackStorePortContractTests extends ReactivePersistenceIntegrationTestBase {

    protected static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final String LOCK_TURN = "SELECT 1 FROM chat.conversation_turn WHERE turn_id = ? FOR UPDATE";
    private static final String LOCK_FEEDBACK = "SELECT 1 FROM chat.feedback f "
            + "JOIN chat.conversation_turn t ON t.id = f.turn_ref WHERE t.turn_id IN (?, ?) FOR UPDATE OF f";

    @Autowired
    protected FeedbackStorePort feedback;

    @Autowired
    private ConversationMemoryPort memory;

    @Autowired
    protected SqlFixtures sql;

    private final ConversationId conversation = new ConversationId(UUID.randomUUID().toString());

    /** The adapter of the same mode, pointed to a database that is not there. */
    protected abstract FeedbackStorePort unreachable();

    @AfterEach
    void removeTestTurns() {
        sql.update("DELETE FROM chat.conversation_turn WHERE conversation_id = $1",
                UUID.fromString(conversation.value()));
    }

    protected String turn(String question) {
        return turn(question, List.of(), null);
    }

    private String turn(String question, List<String> documents, String traceId) {
        return memory.saveTurn(conversation, new ConversationTurn(question, "answer", documents, traceId))
                .block(TIMEOUT);
    }

    protected FeedbackRecord rate(String turnId, FeedbackRating rating, String comment) {
        return feedback.upsert(new SubmitFeedbackCommand(turnId, rating, comment)).block(TIMEOUT);
    }

    protected int ratings(String turnId) {
        return sql.count("SELECT count(*) FROM chat.feedback f JOIN chat.conversation_turn t ON t.id = f.turn_ref "
                + "WHERE t.turn_id = $1", UUID.fromString(turnId));
    }

    @Test
    void aSecondRatingReplacesTheFirstOneAndKeepsItsCreationDate() {
        String turnId = turn("question");

        FeedbackRecord created = rate(turnId, FeedbackRating.UP, null);
        FeedbackRecord updated = rate(turnId, FeedbackRating.DOWN, "La política dice 30 días.");

        assertThat(created.rating()).isEqualTo(FeedbackRating.UP);
        assertThat(created.comment()).isNull();
        assertThat(created.promotedCaseId()).isNull();
        assertThat(created.promotedAt()).isNull();
        assertThat(updated.turnId()).isEqualTo(turnId);
        assertThat(updated.comment()).isEqualTo("La política dice 30 días.");
        assertThat(updated.createdAt()).isEqualTo(created.createdAt());
        assertThat(updated.updatedAt()).isAfterOrEqualTo(created.createdAt());
        assertThat(ratings(turnId)).isEqualTo(1);
    }

    @Test
    void anUnknownTurnIsNotFound() {
        String missing = UUID.randomUUID().toString();

        StepVerifier.create(feedback.upsert(new SubmitFeedbackCommand(missing, FeedbackRating.DOWN, null)))
                .expectError(FeedbackTurnNotFoundException.class)
                .verify(TIMEOUT);
        StepVerifier.create(feedback.promote(missing, "G121", "{}"))
                .expectError(FeedbackTurnNotFoundException.class)
                .verify(TIMEOUT);
    }

    @Test
    void theListingHasTheTotalsTheSuggestedIdAndTheNewestFirst() {
        String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        String older = turn("older", List.of("returns-01-return-policy"), traceId);
        String newer = turn("newer");
        String positive = turn("positive");
        rate(older, FeedbackRating.DOWN, "Comentario 1");
        rate(newer, FeedbackRating.DOWN, null);
        rate(positive, FeedbackRating.UP, "Bien");

        FeedbackListing all = list(null);
        assertThat(all.total()).isEqualTo(2);
        assertThat(all.pendingCount()).isEqualTo(2);
        assertThat(all.promotedCount()).isZero();
        assertThat(all.suggestedNextCaseId()).isEqualTo("G121");
        assertThat(all.items()).extracting(FeedbackItem::turnId).containsExactly(newer, older);
        assertThat(all.items().get(1).deliveredDocuments()).containsExactly("returns-01-return-policy");
        assertThat(all.items().get(1).traceId()).isEqualTo(traceId);
        assertThat(all.items().get(0).deliveredDocuments()).isEmpty();
        assertThat(all.items().get(0).comment()).isNull();

        FeedbackItem promoted = feedback.promote(older, "G121", "{\"id\": \"G121\"}").block(TIMEOUT);
        assertThat(promoted.promotedCaseId()).isEqualTo("G121");
        assertThat(promoted.promotedCaseJsonl()).isEqualTo("{\"id\": \"G121\"}");
        assertThat(promoted.promotedAt()).isNotNull();

        FeedbackListing pending = list(false);
        assertThat(pending.total()).isEqualTo(1);
        assertThat(pending.promotedCount()).isEqualTo(1);
        assertThat(pending.suggestedNextCaseId()).isEqualTo("G122");
        assertThat(pending.items()).extracting(FeedbackItem::turnId).containsExactly(newer);
        FeedbackListing done = list(true);
        assertThat(done.total()).isEqualTo(1);
        assertThat(done.items()).extracting(FeedbackItem::turnId).containsExactly(older);
        assertThat(feedback.list(new ListFeedbackQuery(FeedbackRating.DOWN, null, 1), 120).block(TIMEOUT).items())
                .hasSize(1);
    }

    @Test
    void onlyANegativeRatingThatIsNotPromotedYetCanBePromotedOrChanged() {
        String down = turn("down");
        String otherDown = turn("other down");
        String up = turn("up");
        rate(up, FeedbackRating.UP, null);
        rate(down, FeedbackRating.DOWN, "Mal");
        rate(otherDown, FeedbackRating.DOWN, "Mal 2");

        StepVerifier.create(feedback.promote(up, "G121", "{}"))
                .expectError(FeedbackNotNegativeException.class)
                .verify(TIMEOUT);
        feedback.promote(down, "G121", "{}").block(TIMEOUT);
        StepVerifier.create(feedback.promote(down, "G122", "{}"))
                .expectError(FeedbackAlreadyPromotedException.class)
                .verify(TIMEOUT);
        StepVerifier.create(feedback.promote(otherDown, "G121", "{}"))
                .expectError(FeedbackAlreadyPromotedException.class)
                .verify(TIMEOUT);
        StepVerifier.create(feedback.upsert(new SubmitFeedbackCommand(down, FeedbackRating.UP, "Cambio")))
                .expectError(FeedbackAlreadyPromotedException.class)
                .verify(TIMEOUT);

        assertThat(list(false).items()).extracting(FeedbackItem::turnId).containsExactly(otherDown);
        assertThat(list(true).items()).extracting(FeedbackItem::comment).containsExactly("Mal");
    }

    @Test
    void twoRatingsAtOnceLeaveOneWholeRating() throws Exception {
        String turnId = turn("question");
        CompletableFuture<FeedbackRecord> up;
        CompletableFuture<FeedbackRecord> down;
        try (DatabaseLocks lock = DatabaseLocks.hold(LOCK_TURN, UUID.fromString(turnId))) {
            up = feedback.upsert(new SubmitFeedbackCommand(turnId, FeedbackRating.UP, "bien")).toFuture();
            down = feedback.upsert(new SubmitFeedbackCommand(turnId, FeedbackRating.DOWN, "mal")).toFuture();
            DatabaseLocks.awaitWaiting("FOR UPDATE OF t", 2);
            lock.release();
        }

        assertThat(get(up).rating()).isEqualTo(FeedbackRating.UP);
        assertThat(get(down).rating()).isEqualTo(FeedbackRating.DOWN);
        assertThat(ratings(turnId)).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT f.rating || ':' || f.comment FROM chat.feedback f "
                + "JOIN chat.conversation_turn t ON t.id = f.turn_ref WHERE t.turn_id = $1", String.class,
                UUID.fromString(turnId))).isIn("UP:bien", "DOWN:mal");
    }

    @Test
    void twoPromotionsOfTheSameTurnAtOnceLetExactlyOneWin() throws Exception {
        String turnId = turn("question");
        rate(turnId, FeedbackRating.DOWN, null);

        assertThat(promoteBoth(turnId, "G121", turnId, "G122")).isEqualTo(1);
        assertThat(list(true).items()).extracting(FeedbackItem::turnId).containsExactly(turnId);
    }

    @Test
    void theSameCaseIdForTwoTurnsAtOnceLetsExactlyOneWin() throws Exception {
        String first = turn("first");
        String second = turn("second");
        rate(first, FeedbackRating.DOWN, null);
        rate(second, FeedbackRating.DOWN, null);

        assertThat(promoteBoth(first, "G121", second, "G121")).isEqualTo(1);
        assertThat(list(true).items()).hasSize(1);
        assertThat(list(false).items()).hasSize(1);
    }

    @Test
    void anUnreachableDatabaseIsAMemoryException() {
        FeedbackStorePort broken = unreachable();
        String turnId = UUID.randomUUID().toString();

        StepVerifier.create(broken.upsert(new SubmitFeedbackCommand(turnId, FeedbackRating.UP, null)))
                .expectErrorSatisfies(error -> assertMemoryFailure(error, MemoryOperation.WRITE))
                .verify(TIMEOUT);
        StepVerifier.create(broken.promote(turnId, "G121", "{}"))
                .expectErrorSatisfies(error -> assertMemoryFailure(error, MemoryOperation.WRITE))
                .verify(TIMEOUT);
        StepVerifier.create(broken.list(new ListFeedbackQuery(FeedbackRating.DOWN, null, 10), 120))
                .expectErrorSatisfies(error -> assertMemoryFailure(error, MemoryOperation.READ))
                .verify(TIMEOUT);
    }

    @Test
    void theCallsDoNotBlockAThreadOfTheEventLoop() {
        String turnId = turn("question");

        StepVerifier.create(feedback.upsert(new SubmitFeedbackCommand(turnId, FeedbackRating.DOWN, "Motivo"))
                        .subscribeOn(Schedulers.parallel()))
                .expectNextMatches(record -> record.rating() == FeedbackRating.DOWN)
                .expectComplete()
                .verify(TIMEOUT);
    }

    private static void assertMemoryFailure(Throwable error, MemoryOperation operation) {
        assertThat(error).isInstanceOfSatisfying(ConversationMemoryException.class,
                failure -> assertThat(failure.getOperation()).isEqualTo(operation));
    }

    private FeedbackListing list(Boolean promoted) {
        return feedback.list(new ListFeedbackQuery(FeedbackRating.DOWN, promoted, 100), 120).block(TIMEOUT);
    }

    /** Runs two promotions while the ratings are locked and returns how many succeeded. */
    private int promoteBoth(String turnA, String caseA, String turnB, String caseB) throws Exception {
        CompletableFuture<FeedbackItem> a;
        CompletableFuture<FeedbackItem> b;
        try (DatabaseLocks lock = DatabaseLocks.hold(
                LOCK_FEEDBACK, UUID.fromString(turnA), UUID.fromString(turnB))) {
            a = feedback.promote(turnA, caseA, "{}").toFuture();
            b = feedback.promote(turnB, caseB, "{}").toFuture();
            DatabaseLocks.awaitWaiting("FOR UPDATE OF f", 2);
            lock.release();
        }
        return succeeded(a) + succeeded(b);
    }

    private static int succeeded(CompletableFuture<FeedbackItem> promotion)
            throws InterruptedException, TimeoutException {
        try {
            get(promotion);
            return 1;
        } catch (ExecutionException error) {
            assertThat(error.getCause()).isInstanceOf(FeedbackAlreadyPromotedException.class);
            return 0;
        }
    }

    private static <T> T get(CompletableFuture<T> future)
            throws InterruptedException, ExecutionException, TimeoutException {
        return future.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
    }
}

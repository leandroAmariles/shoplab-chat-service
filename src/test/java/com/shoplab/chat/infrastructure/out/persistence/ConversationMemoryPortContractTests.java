package com.shoplab.chat.infrastructure.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.domain.exception.ConversationMemoryException;
import com.shoplab.chat.domain.model.ConversationId;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.enums.MemoryOperation;
import com.shoplab.chat.shared.exception.ResponseCodeEnum;
import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import com.shoplab.chat.support.SqlFixtures;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

/**
 * What {@link ConversationMemoryPort} promises whatever adapter is behind it (contracts/persistence-contract.md,
 * LAB-137). One subclass per persistence mode runs it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
abstract class ConversationMemoryPortContractTests extends ReactivePersistenceIntegrationTestBase {

    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    @Autowired
    protected ConversationMemoryPort memory;

    @Autowired
    private SqlFixtures sql;

    private final ConversationId first = new ConversationId(UUID.randomUUID().toString());
    private final ConversationId second = new ConversationId(UUID.randomUUID().toString());

    /** The adapter of the same mode, pointed to a database that is not there. */
    protected abstract ConversationMemoryPort unreachable();

    @AfterEach
    void removeTestTurns() {
        sql.update("DELETE FROM chat.conversation_turn WHERE conversation_id IN ($1, $2)",
                UUID.fromString(first.value()), UUID.fromString(second.value()));
    }

    @Test
    void theMostRecentTurnsComeBackFromOldestToNewest() {
        save(first, "one", "uno");
        save(first, "two", "dos");
        save(first, "three", "tres");
        save(second, "other", "otra");

        StepVerifier.create(memory.recent(first, 2))
                .expectNext(List.of(new ConversationTurn("two", "dos"), new ConversationTurn("three", "tres")))
                .expectComplete()
                .verify(TIMEOUT);
    }

    @Test
    void aConversationWithoutTurnsAndALimitThatIsNotPositiveReadNothing() {
        StepVerifier.create(memory.recent(first, 5)).expectNext(List.of()).expectComplete().verify(TIMEOUT);
        save(first, "one", "uno");

        StepVerifier.create(memory.recent(first, 0)).expectNext(List.of()).expectComplete().verify(TIMEOUT);
        StepVerifier.create(memory.recent(first, -1)).expectNext(List.of()).expectComplete().verify(TIMEOUT);
    }

    @Test
    void turnsOfTheSameInstantKeepTheOrderInWhichTheyWereInserted() {
        sql.update("""
                INSERT INTO chat.conversation_turn (conversation_id, question, answer)
                VALUES ($1, 'one', 'uno'), ($1, 'two', 'dos')
                """, UUID.fromString(first.value()));

        StepVerifier.create(memory.recent(first, 5))
                .expectNext(List.of(new ConversationTurn("one", "uno"), new ConversationTurn("two", "dos")))
                .expectComplete()
                .verify(TIMEOUT);
    }

    @Test
    void awkwardTextIsStoredAndReadBackIdentical() {
        String question = "¿Cuánto cuesta el 100% de 'envío'? \"ahora\"\n\tÑandú 😀 ; DROP TABLE x; -- $1";
        String answer = "Línea 1\nLínea 2 [1] con %s y ? y \\ barra";
        save(first, question, answer);

        StepVerifier.create(memory.recent(first, 1))
                .expectNext(List.of(new ConversationTurn(question, answer)))
                .expectComplete()
                .verify(TIMEOUT);
    }

    @Test
    void theSavedTurnHasAnIdentifierItsDocumentsAndItsTrace() {
        String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        List<String> documents = List.of("returns-01-return-policy", "returns-05-faq-returns");

        String turnId = memory.saveTurn(first, new ConversationTurn("question", "answer", documents, traceId))
                .block(TIMEOUT);

        assertThat(sql.queryForObject(
                "SELECT trace_id FROM chat.conversation_turn WHERE turn_id = $1", String.class,
                UUID.fromString(turnId))).isEqualTo(traceId);
        assertThat(sql.queryForObject(
                "SELECT delivered_documents FROM chat.conversation_turn WHERE turn_id = $1", String[].class,
                UUID.fromString(turnId))).containsExactlyElementsOf(documents);
    }

    @Test
    void aTurnWithoutDocumentsNorTraceIsStoredWithAnEmptyListAndNoTrace() {
        String turnId = memory.saveTurn(first, new ConversationTurn("question", "answer", List.of(), null))
                .block(TIMEOUT);

        assertThat(sql.count("SELECT count(*) FROM chat.conversation_turn WHERE turn_id = $1 "
                + "AND delivered_documents = '{}' AND trace_id IS NULL", UUID.fromString(turnId))).isEqualTo(1);
    }

    @Test
    void theCallsDoNotBlockAThreadOfTheEventLoop() {
        StepVerifier.create(memory.saveTurn(first, new ConversationTurn("one", "uno"))
                        .subscribeOn(Schedulers.parallel())
                        .then(memory.recent(first, 5).subscribeOn(Schedulers.parallel())))
                .expectNext(List.of(new ConversationTurn("one", "uno")))
                .expectComplete()
                .verify(TIMEOUT);
    }

    @Test
    void anUnreachableDatabaseIsAMemoryExceptionWithoutTheTextOfTheTurn() {
        ConversationMemoryPort broken = unreachable();

        StepVerifier.create(broken.saveTurn(first, new ConversationTurn("the secret question", "the secret answer")))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOfSatisfying(ConversationMemoryException.class, failure -> {
                        assertThat(failure.getOperation()).isEqualTo(MemoryOperation.WRITE);
                        assertThat(failure.getResponseCode())
                                .isEqualTo(ResponseCodeEnum.CHAT_MEMORY_UNAVAILABLE);
                    });
                    assertThat(error.getMessage()).doesNotContain("secret").doesNotContain(first.value());
                })
                .verify(TIMEOUT);
        StepVerifier.create(broken.recent(first, 5))
                .expectErrorSatisfies(error -> assertThat(error).isInstanceOfSatisfying(
                        ConversationMemoryException.class,
                        failure -> assertThat(failure.getOperation()).isEqualTo(MemoryOperation.READ)))
                .verify(TIMEOUT);
    }

    private void save(ConversationId id, String question, String answer) {
        memory.saveTurn(id, new ConversationTurn(question, answer)).block(TIMEOUT);
    }
}

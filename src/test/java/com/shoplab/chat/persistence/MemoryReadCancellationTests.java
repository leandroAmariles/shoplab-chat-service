package com.shoplab.chat.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.domain.model.ConversationId;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.support.DatabaseLocks;
import com.shoplab.chat.support.ReactivePersistenceIntegrationTestBase;
import com.shoplab.chat.support.SqlFixtures;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.LockSupport;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.Disposable;

/**
 * Cancelling the read of the history stops the statement in PostgreSQL and never reaches a later one (LAB-137,
 * research D-3). The pool has one connection, so every read after a cancellation needs what the cancellation left.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class MemoryReadCancellationTests extends ReactivePersistenceIntegrationTestBase {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final String READ = "SELECT question, answer FROM chat.conversation_turn";
    private static final String LOCK = "LOCK TABLE chat.conversation_turn IN ACCESS EXCLUSIVE MODE";

    @Autowired
    private ConversationMemoryPort memory;

    @Autowired
    private MeterRegistry meters;

    @Autowired
    private SqlFixtures sql;

    private final ConversationId conversation = new ConversationId(UUID.randomUUID().toString());
    private final List<ConversationTurn> stored = List.of(new ConversationTurn("one", "uno"));

    @DynamicPropertySource
    static void pool(DynamicPropertyRegistry registry) {
        registry.add("shoplab.persistence.mode", () -> "r2dbc");
        registry.add("spring.r2dbc.pool.initial-size", () -> "1");
        registry.add("spring.r2dbc.pool.max-size", () -> "1");
    }

    @BeforeEach
    void storeATurn() {
        memory.saveTurn(conversation, stored.get(0)).block(TIMEOUT);
    }

    @AfterEach
    void removeTestTurns() {
        sql.update("DELETE FROM chat.conversation_turn WHERE conversation_id = $1",
                UUID.fromString(conversation.value()));
    }

    @Test
    void theStatementDisappearsFromTheServerWhileTheLockIsStillHeld() {
        for (int cycle = 0; cycle < 3; cycle++) {
            try (DatabaseLocks lock = DatabaseLocks.hold(LOCK)) {
                Disposable read = memory.recent(conversation, 5).subscribe();
                DatabaseLocks.awaitWaiting(READ, 1);

                read.dispose();

                Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> DatabaseLocks.waiting(READ) == 0);
                lock.release();
            }
            assertThat(memory.recent(conversation, 5).block(TIMEOUT)).isEqualTo(stored);
        }
        awaitNoConnectionInUse();
    }

    @Test
    void twoHundredCancellationsNeverCancelTheStatementThatComesNext() {
        for (int cycle = 0; cycle < 200; cycle++) {
            Disposable read = memory.recent(conversation, 5).subscribe();
            LockSupport.parkNanos(ThreadLocalRandom.current().nextLong(3_000_000));
            read.dispose();

            assertThat(memory.recent(conversation, 5).block(TIMEOUT)).isEqualTo(stored);
        }
        awaitNoConnectionInUse();
    }

    @Test
    void severalCancellationsInARowDoNotBreakTheNextAcquisition() {
        try (DatabaseLocks lock = DatabaseLocks.hold(LOCK)) {
            for (int cycle = 0; cycle < 5; cycle++) {
                Disposable read = memory.recent(conversation, 5).subscribe();
                DatabaseLocks.awaitWaiting(READ, 1);
                read.dispose();
                Awaitility.await().atMost(Duration.ofSeconds(2)).until(() -> DatabaseLocks.waiting(READ) == 0);
            }
            lock.release();
        }

        assertThat(memory.recent(conversation, 5).block(TIMEOUT)).isEqualTo(stored);
        awaitNoConnectionInUse();
    }

    @Test
    void cancellingWhileThePoolIsBusyStopsWaitingWithoutTouchingTheOtherRead() {
        try (DatabaseLocks lock = DatabaseLocks.hold(LOCK)) {
            var busy = memory.recent(conversation, 5).toFuture();
            DatabaseLocks.awaitWaiting(READ, 1);
            Disposable waiting = memory.recent(conversation, 5).subscribe();

            waiting.dispose();

            assertThat(DatabaseLocks.waiting(READ)).isEqualTo(1);
            lock.release();
            assertThat(busy.join()).isEqualTo(stored);
        }
        awaitNoConnectionInUse();
    }

    @Test
    void theReadIsStillObservedByTheProxy() {
        long before = observedQueries();

        memory.recent(conversation, 5).block(TIMEOUT);

        Awaitility.await().atMost(TIMEOUT).until(() -> observedQueries() > before);
    }

    private long observedQueries() {
        return meters.find("r2dbc.query").timers().stream().mapToLong(timer -> timer.count()).sum();
    }

    private void awaitNoConnectionInUse() {
        Awaitility.await().atMost(TIMEOUT)
                .until(() -> meters.get("r2dbc.pool.acquired").gauge().value() == 0.0);
    }
}

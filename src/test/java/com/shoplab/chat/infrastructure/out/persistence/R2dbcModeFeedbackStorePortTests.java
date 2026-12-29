package com.shoplab.chat.infrastructure.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shoplab.chat.application.port.out.FeedbackStorePort;
import com.shoplab.chat.domain.model.SubmitFeedbackCommand;
import com.shoplab.chat.domain.model.enums.FeedbackRating;
import com.shoplab.chat.infrastructure.out.persistence.r2dbc.R2dbcFeedbackAdapter;
import com.shoplab.chat.support.DatabaseLocks;
import io.micrometer.core.instrument.MeterRegistry;
import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.ConnectionFactory;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.r2dbc.connection.R2dbcTransactionManager;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import reactor.core.Disposable;

/** The battery of the feedback port with {@code shoplab.persistence.mode=r2dbc}, plus cancellation. */
class R2dbcModeFeedbackStorePortTests extends FeedbackStorePortContractTests {

    @Autowired
    private MeterRegistry meters;

    @DynamicPropertySource
    static void mode(DynamicPropertyRegistry registry) {
        registry.add("shoplab.persistence.mode", () -> "r2dbc");
    }

    @Override
    protected FeedbackStorePort unreachable() {
        ConnectionFactory nothing = ConnectionFactories.get("r2dbc:postgresql://nobody:nothing@localhost:1/none");
        return new R2dbcFeedbackAdapter(DatabaseClient.create(nothing), new R2dbcTransactionManager(nothing));
    }

    @Test
    void theR2dbcAdapterIsTheOneInUse() {
        assertThat(feedback).isInstanceOf(R2dbcFeedbackAdapter.class);
    }

    @Test
    void cancellingARatingInProgressWritesNothingAndReturnsTheConnection() {
        String turnId = turn("question");

        try (DatabaseLocks lock = DatabaseLocks.hold(
                "SELECT 1 FROM chat.conversation_turn WHERE turn_id = ? FOR UPDATE", UUID.fromString(turnId))) {
            Disposable rating = feedback.upsert(new SubmitFeedbackCommand(turnId, FeedbackRating.UP, null))
                    .subscribe();
            DatabaseLocks.awaitWaiting("FOR UPDATE OF t", 1);
            rating.dispose();
            lock.release();
        }

        awaitNoConnectionInUse();
        assertThat(ratings(turnId)).isZero();
    }

    @Test
    void cancellingAPromotionInProgressWritesNothingAndReturnsTheConnection() {
        String turnId = turn("question");
        rate(turnId, FeedbackRating.DOWN, null);

        try (DatabaseLocks lock = DatabaseLocks.hold("SELECT 1 FROM chat.feedback FOR UPDATE")) {
            Disposable promotion = feedback.promote(turnId, "G121", "{}").subscribe();
            DatabaseLocks.awaitWaiting("FOR UPDATE OF f", 1);
            promotion.dispose();
            lock.release();
        }

        awaitNoConnectionInUse();
        assertThat(sql.count("SELECT count(*) FROM chat.feedback WHERE promoted_case_id IS NOT NULL")).isZero();
    }

    @Test
    void aDuplicateKeyOfTheDriverArrivesAsDuplicateKeyException() {
        String first = turn("first");
        String second = turn("second");
        rate(first, FeedbackRating.DOWN, null);
        rate(second, FeedbackRating.DOWN, null);
        feedback.promote(first, "G121", "{}").block(TIMEOUT);

        assertThatThrownBy(() -> sql.update("UPDATE chat.feedback SET promoted_case_id = $1, "
                + "promoted_case_jsonl = '{}', promoted_at = now() WHERE promoted_case_id IS NULL", "G121"))
                .isInstanceOf(DuplicateKeyException.class);
    }

    private void awaitNoConnectionInUse() {
        Awaitility.await().atMost(TIMEOUT)
                .until(() -> meters.get("r2dbc.pool.acquired").gauge().value() == 0.0);
    }
}

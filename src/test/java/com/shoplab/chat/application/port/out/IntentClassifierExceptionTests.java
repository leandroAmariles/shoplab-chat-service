package com.shoplab.chat.application.port.out;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.application.port.out.IntentClassifierException.Kind;
import org.junit.jupiter.api.Test;

/** The closed vocabulary of remote classifier failures (specs/LAB-121, contracts/configuration-observability.md). */
class IntentClassifierExceptionTests {

    @Test
    void carriesTheKindAndNamesItInTheMessage() {
        IntentClassifierException failure = new IntentClassifierException(Kind.NOT_READY, "status 503");

        assertThat(failure.kind()).isEqualTo(Kind.NOT_READY);
        assertThat(failure).hasMessage("NOT_READY: status 503");
    }

    @Test
    void keepsTheCause() {
        RuntimeException cause = new RuntimeException("refused");

        assertThat(new IntentClassifierException(Kind.UNREACHABLE, "no connection", cause)).hasCause(cause);
    }

    @Test
    void theTagsAreTheMetricVocabulary() {
        assertThat(Kind.UNREACHABLE.tagValue()).isEqualTo("error");
        assertThat(Kind.NOT_READY.tagValue()).isEqualTo("not_ready");
        assertThat(Kind.REJECTED.tagValue()).isEqualTo("rejected");
        assertThat(Kind.SERVER_ERROR.tagValue()).isEqualTo("server_error");
        assertThat(Kind.INVALID_RESPONSE.tagValue()).isEqualTo("invalid_response");
    }
}

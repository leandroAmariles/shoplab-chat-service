package com.shoplab.chat.application.port.out;

import java.io.Serial;

/**
 * Why a remote intent classifier could not give a usable answer (specs/LAB-121). The turn never fails because of it:
 * it is searched without an intent filter. The message names the kind and never carries the customer's text or the body
 * of the answer.
 */
public class IntentClassifierException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    /** The closed set of failures, which is also the vocabulary of the metric and the log. */
    public enum Kind {
        /** The service did not answer: connection refused, reset or no route. */
        UNREACHABLE("error"),
        /** The service answered 503: it has no model loaded yet. */
        NOT_READY("not_ready"),
        /** The service rejected the request (413 or 422). */
        REJECTED("rejected"),
        /** Any other error status of the service. */
        SERVER_ERROR("server_error"),
        /** The answer is not valid by the contract. */
        INVALID_RESPONSE("invalid_response");

        private final String tagValue;

        Kind(String tagValue) {
            this.tagValue = tagValue;
        }

        public String tagValue() {
            return tagValue;
        }
    }

    private final Kind kind;

    public IntentClassifierException(Kind kind, String detail) {
        super(kind + ": " + detail);
        this.kind = kind;
    }

    public IntentClassifierException(Kind kind, String detail, Throwable cause) {
        super(kind + ": " + detail, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}

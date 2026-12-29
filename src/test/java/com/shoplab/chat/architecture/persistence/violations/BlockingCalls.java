package com.shoplab.chat.architecture.persistence.violations;

/** Fixture: a class named {@code BlockingCalls} that is not used by anyone and has no JDBC of its own. */
public final class BlockingCalls {

    private BlockingCalls() {
    }

    public static <T> T await(T value) {
        return value;
    }
}

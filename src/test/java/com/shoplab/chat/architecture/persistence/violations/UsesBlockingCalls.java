package com.shoplab.chat.architecture.persistence.violations;

/** Fixture: depends on {@code BlockingCalls}, the bridge from reactive code to blocking code. */
public class UsesBlockingCalls {

    public String blockingRead(String value) {
        return BlockingCalls.await(value);
    }
}

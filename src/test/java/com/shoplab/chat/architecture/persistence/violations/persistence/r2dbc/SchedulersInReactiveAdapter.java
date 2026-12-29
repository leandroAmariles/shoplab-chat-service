package com.shoplab.chat.architecture.persistence.violations.persistence.r2dbc;

import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Fixture: a reactive persistence adapter that picks a scheduler, which a non-blocking adapter never needs. */
public class SchedulersInReactiveAdapter {

    public Mono<String> value() {
        return Mono.just("x").subscribeOn(Schedulers.boundedElastic());
    }
}

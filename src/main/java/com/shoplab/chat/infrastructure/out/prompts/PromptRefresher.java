package com.shoplab.chat.infrastructure.out.prompts;

import com.shoplab.chat.domain.model.enums.PromptName;
import com.shoplab.chat.infrastructure.out.prompts.CachedPromptCatalog.RefreshOutcome;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import reactor.core.publisher.Mono;

/**
 * Keeps the prompts of the catalog up to date (LAB-85). At start-up it loads the four prompts in parallel and waits as
 * much as the request timeout: the application is not declared ready before, so with a healthy Langfuse the first turn
 * already uses the labelled version, and with Langfuse down the start costs one timeout at most and the chat begins
 * with the default texts. Then it asks again every interval, in the background: that interval is the longest a change
 * of label takes to reach the chat. The seeding of missing prompts runs after each load, at start-up and in every
 * periodic pass, without holding the start (LAB-146).
 */
public final class PromptRefresher implements ApplicationRunner, DisposableBean {

    private static final Logger LOG = LoggerFactory.getLogger(PromptRefresher.class);
    private static final String THREAD_NAME = "prompt-refresher";

    private final CachedPromptCatalog catalog;
    private final PromptPublisher publisher;
    private final Duration refreshInterval;
    private final Duration startupWait;
    private final boolean publishMissing;
    private final ScheduledExecutorService scheduler;
    private final AtomicBoolean passRunning = new AtomicBoolean();

    public PromptRefresher(CachedPromptCatalog catalog, PromptPublisher publisher, Duration refreshInterval,
            Duration requestTimeout, boolean publishMissing) {
        this(catalog, publisher, refreshInterval, requestTimeout, publishMissing, Executors
                .newSingleThreadScheduledExecutor(task -> {
                    Thread thread = new Thread(task, THREAD_NAME);
                    thread.setDaemon(true);
                    return thread;
                }));
    }

    PromptRefresher(CachedPromptCatalog catalog, PromptPublisher publisher, Duration refreshInterval,
            Duration requestTimeout, boolean publishMissing, ScheduledExecutorService scheduler) {
        this.catalog = catalog;
        this.publisher = publisher;
        this.refreshInterval = refreshInterval;
        this.startupWait = requestTimeout.plusMillis(500);
        this.publishMissing = publishMissing;
        this.scheduler = scheduler;
    }

    @Override
    public void run(@NonNull ApplicationArguments args) {
        Map<PromptName, RefreshOutcome> outcomes = loadAtStartup();
        guarded(seedMissing(outcomes)).subscribe();
        scheduler.scheduleWithFixedDelay(this::refreshInBackground, refreshInterval.toMillis(),
                refreshInterval.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * One pass: reads the four prompts and, with the publication of missing prompts on, creates the ones Langfuse
     * answered "does not exist" for (LAB-146). Every pass does it, so a Langfuse that was down at start-up is seeded as
     * soon as it answers. Only one pass runs at a time: the one that arrives while another is running is skipped, so two
     * of them never create the same version.
     */
    Mono<Void> pass() {
        return guarded(Mono.defer(catalog::refreshAll).flatMap(this::seedMissing));
    }

    private Mono<Void> guarded(Mono<Void> work) {
        if (!passRunning.compareAndSet(false, true)) {
            LOG.debug("A pass of the prompts refresh is still running, this one is skipped");
            return Mono.empty();
        }
        return work
                .onErrorResume(error -> {
                    LOG.warn("A pass of the prompts refresh ended with an error: {}",
                            error.getClass().getSimpleName());
                    return Mono.empty();
                })
                .doFinally(signal -> passRunning.set(false));
    }

    /** Publishes the prompts of the outcomes that Langfuse does not have, and loads the ones it created. */
    private Mono<Void> seedMissing(Map<PromptName, RefreshOutcome> outcomes) {
        if (!publishMissing) {
            return Mono.empty();
        }
        List<PromptName> missing = outcomes.entrySet().stream()
                .filter(entry -> entry.getValue() == RefreshOutcome.MISSING)
                .map(Map.Entry::getKey)
                .toList();
        if (missing.isEmpty()) {
            return Mono.empty();
        }
        return publisher.publishMissing(missing)
                .flatMapIterable(created -> created)
                .flatMap(catalog::refresh)
                .then();
    }

    /** One pass of the periodic refresh; a failure of it never stops the next one. */
    void refreshInBackground() {
        try {
            pass().subscribe();
        } catch (RuntimeException e) {
            passRunning.set(false);
            LOG.warn("A pass of the prompts refresh could not be started: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * Waits for the first load on the start-up thread, which is not part of any reactive chain, so the application is
     * not declared ready before it (or before one request timeout). A future is waited on, not a publisher: the wait
     * never happens on an event loop.
     */
    private Map<PromptName, RefreshOutcome> loadAtStartup() {
        CompletableFuture<Map<PromptName, RefreshOutcome>> load = catalog.refreshAll().toFuture();
        try {
            return load.get(startupWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            load.cancel(true);
        } catch (TimeoutException | ExecutionException | RuntimeException e) {
            load.cancel(true);
            LOG.warn("The prompts could not be loaded at start-up, the default texts are used: {}",
                    e.getClass().getSimpleName());
        }
        return Map.of();
    }

    @Override
    public void destroy() {
        scheduler.shutdownNow();
    }
}

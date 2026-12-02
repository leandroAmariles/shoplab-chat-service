package com.shoplab.chat.application.usecase;

import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.application.port.out.QueryRewriterPort;
import com.shoplab.chat.config.MemoryProperties;
import com.shoplab.chat.config.QueryRewriteProperties;
import com.shoplab.chat.domain.model.ConversationTurn;
import com.shoplab.chat.domain.model.QueryRewriteRequest;
import com.shoplab.chat.domain.model.RewrittenQueryPlan;
import com.shoplab.chat.domain.model.RewrittenQueryResult;
import com.shoplab.chat.domain.model.enums.QueryRewriteFallbackReason;
import com.shoplab.chat.infrastructure.out.gateway.GatewayQueryRewriterAdapter.InvalidRewriteOutputException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Prepares the search query plan for a chat turn: optional history-aware rewriting (US1), optional multi-query
 * expansion (US2), and automatic deterministic fallback on timeout/error (US4) (specs/LAB-37).
 */
@Service
public class QueryPreparationService {

    private static final Logger LOG = LoggerFactory.getLogger(QueryPreparationService.class);
    private static final Pattern LEADING_MARKER = Pattern.compile("^\\s*(?:\\d+[.)]|[-*•])\\s+");

    private final QueryRewriterPort queryRewriter;
    private final FollowUpQuery followUpQuery;
    private final QueryRewriteProperties properties;
    private final MemoryProperties memoryProperties;
    private final ChatMetricsPort metrics;

    public QueryPreparationService(
            QueryRewriterPort queryRewriter,
            FollowUpQuery followUpQuery,
            QueryRewriteProperties properties,
            MemoryProperties memoryProperties,
            ChatMetricsPort metrics) {
        this.queryRewriter = queryRewriter;
        this.followUpQuery = followUpQuery;
        this.properties = properties;
        this.memoryProperties = memoryProperties;
        this.metrics = metrics;
    }

    public Mono<RewrittenQueryPlan> prepare(String message, List<ConversationTurn> history) {
        List<ConversationTurn> safeHistory = history == null ? List.of() : history;
        boolean rewriteWithHistory = Boolean.TRUE.equals(properties.rewriteEnabled()) && !safeHistory.isEmpty();
        boolean expandMultiQuery = Boolean.TRUE.equals(properties.multiQueryEnabled());

        if (!rewriteWithHistory && !expandMultiQuery) {
            String deterministic = deterministicFallback(message, safeHistory);
            return Mono.just(RewrittenQueryPlan.single(message, deterministic, Optional.empty()));
        }

        List<ConversationTurn> window = sliceHistory(safeHistory, properties.historyTurns());
        int maxVariants = expandMultiQuery ? Math.max(0, properties.maxQueries() - 1) : 0;
        QueryRewriteRequest request = new QueryRewriteRequest(
                message, window, rewriteWithHistory, expandMultiQuery, maxVariants);

        long startedAt = System.nanoTime();
        return queryRewriter.rewrite(request)
                .timeout(properties.timeout())
                .map(result -> buildPlan(message, result, rewriteWithHistory, expandMultiQuery))
                .doOnNext(plan -> metrics.recordQueryRewrite(
                        Duration.ofNanos(System.nanoTime() - startedAt),
                        plan.rewritten(),
                        plan.multiQueryUsed(),
                        plan.queries().size(),
                        null))
                .onErrorResume(error -> {
                    QueryRewriteFallbackReason reason = classifyError(error);
                    Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);
                    metrics.recordQueryRewrite(elapsed, false, false, 1, reason);
                    LOG.warn("Query rewrite fallback applied: reason={}, historyTurns={}, messageLength={}",
                            reason, window.size(), message.length());
                    String deterministic = deterministicFallback(message, safeHistory);
                    return Mono.just(RewrittenQueryPlan.single(message, deterministic, Optional.of(reason)));
                });
    }

    private RewrittenQueryPlan buildPlan(String originalMessage, RewrittenQueryResult result,
            boolean rewriteWithHistory, boolean expandMultiQuery) {
        String normalizedStandalone = normalizeQuery(result.standaloneQuery());
        if (rewriteWithHistory && normalizedStandalone.isBlank()) {
            throw new InvalidRewriteOutputException("standaloneQuery was blank when rewriteWithHistory=true");
        }
        String baseQuery = rewriteWithHistory ? normalizedStandalone : originalMessage.trim();
        boolean rewritten = rewriteWithHistory && !baseQuery.equals(originalMessage.trim());

        List<String> queries = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        addIfUnique(baseQuery, queries, seen);

        if (expandMultiQuery) {
            for (String variant : result.variants()) {
                if (queries.size() >= properties.maxQueries()) {
                    break;
                }
                addIfUnique(normalizeQuery(variant), queries, seen);
            }
        }
        return new RewrittenQueryPlan(
                originalMessage,
                baseQuery,
                queries,
                rewritten,
                queries.size() > 1,
                Optional.empty());
    }

    private String deterministicFallback(String message, List<ConversationTurn> history) {
        return followUpQuery.compose(
                message, history, memoryProperties.retrievalTurns(), memoryProperties.maxHistoryCharacters());
    }

    private static List<ConversationTurn> sliceHistory(List<ConversationTurn> history, int limit) {
        if (limit <= 0 || history.isEmpty()) {
            return List.of();
        }
        int from = Math.max(0, history.size() - limit);
        return history.subList(from, history.size());
    }

    private static void addIfUnique(String query, List<String> target, Set<String> seen) {
        if (query == null || query.isBlank()) {
            return;
        }
        String key = query.toLowerCase(Locale.ROOT);
        if (seen.add(key)) {
            target.add(query);
        }
    }

    static String normalizeQuery(String raw) {
        if (raw == null) {
            return "";
        }
        String stripped = LEADING_MARKER.matcher(raw).replaceFirst("");
        return stripped.trim();
    }

    private static QueryRewriteFallbackReason classifyError(Throwable error) {
        if (error instanceof TimeoutException) {
            return QueryRewriteFallbackReason.TIMEOUT;
        }
        if (error instanceof InvalidRewriteOutputException) {
            return QueryRewriteFallbackReason.INVALID_OUTPUT;
        }
        return QueryRewriteFallbackReason.MODEL_ERROR;
    }
}

package com.shoplab.chat.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * Settings of the reranking of the retrieved candidates under {@code shoplab.chat.rerank} (specs/LAB-38). It is off by
 * default: it is turned on once the evaluation shows it helps.
 *
 * @param enabled           whether the chat reranks; when it does not, the search and the answer are as before LAB-38
 * @param candidatePoolSize candidates asked of the search and sent to the reranker (from 1 to
 *                          {@value RagProperties#MAX_TOP_K})
 * @param finalTopK         fragments kept after reranking, which are the ones the answer is given and cites
 *                          (from 1 to {@code candidatePoolSize})
 * @param timeout           longest wait for the reranker; after it the order of the search is kept
 * @param baseUrl           address of {@code rerank-service}
 */
@ConfigurationProperties("shoplab.chat.rerank")
public record RerankProperties(Boolean enabled, Integer candidatePoolSize, Integer finalTopK, Duration timeout,
        String baseUrl) {

    private static final int DEFAULT_CANDIDATE_POOL_SIZE = 20;
    private static final int DEFAULT_FINAL_TOP_K = 5;
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(2);
    private static final String DEFAULT_BASE_URL = "http://localhost:8087";

    @ConstructorBinding
    public RerankProperties {
        enabled = enabled == null ? Boolean.FALSE : enabled;
        candidatePoolSize = candidatePoolSize == null ? DEFAULT_CANDIDATE_POOL_SIZE : candidatePoolSize;
        finalTopK = finalTopK == null ? DEFAULT_FINAL_TOP_K : finalTopK;
        timeout = timeout == null ? DEFAULT_TIMEOUT : timeout;
        baseUrl = baseUrl == null || baseUrl.isBlank() ? DEFAULT_BASE_URL : baseUrl;
        if (candidatePoolSize < 1 || candidatePoolSize > RagProperties.MAX_TOP_K) {
            throw new IllegalArgumentException("shoplab.chat.rerank.candidate-pool-size must be between 1 and "
                    + RagProperties.MAX_TOP_K + " but was " + candidatePoolSize);
        }
        if (finalTopK < 1 || finalTopK > candidatePoolSize) {
            throw new IllegalArgumentException("shoplab.chat.rerank.final-top-k must be between 1 and "
                    + "candidate-pool-size (" + candidatePoolSize + ") but was " + finalTopK);
        }
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("shoplab.chat.rerank.timeout must be positive but was " + timeout);
        }
    }

    /** The settings of a chat that does not rerank. */
    public static RerankProperties disabled() {
        return new RerankProperties(false, null, null, null, null);
    }

    /** Whether the chat reranks. */
    public boolean isEnabled() {
        return Boolean.TRUE.equals(enabled);
    }
}

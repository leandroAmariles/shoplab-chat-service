package com.shoplab.chat.config;

import com.shoplab.chat.domain.model.constants.ChatConstants;
import com.shoplab.chat.domain.model.enums.NoContextMode;
import com.shoplab.chat.domain.model.enums.SearchMode;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

/**
 * Settings of the retrieval-augmented answers under {@code shoplab.chat.rag}. The two user messages (with and without
 * context) are the {@code chat-context} and {@code chat-empty-context} prompts (LAB-85), not settings.
 *
 * @param topK                 fragments asked of the search for each question (from 1 to 20)
 * @param similarityThreshold  lowest similarity a fragment may have (from 0.0 to 1.0, default 0.6); 0.0 keeps
 *                             everything
 * @param maxContextCharacters most characters of context handed to the model (at least 500)
 * @param noContextMode        what to do without useful context: {@code FIXED_MESSAGE} (default) or {@code MODEL}
 * @param noContextMessage     the answer in {@code FIXED_MESSAGE} mode
 * @param searchMode           how the knowledge search retrieves fragments: {@code VECTOR} (default) or
 *                             {@code HYBRID}, in any capitalization (specs/LAB-35)
 */
@ConfigurationProperties("shoplab.chat.rag")
public record RagProperties(Integer topK, Double similarityThreshold, Integer maxContextCharacters,
        NoContextMode noContextMode, String noContextMessage, SearchMode searchMode) {

    public static final int MAX_TOP_K = 20;

    private static final int DEFAULT_TOP_K = 4;
    private static final double DEFAULT_SIMILARITY_THRESHOLD = 0.6;
    private static final int DEFAULT_MAX_CONTEXT_CHARACTERS = 8000;
    private static final int MIN_CONTEXT_CHARACTERS = 500;

    @ConstructorBinding
    public RagProperties {
        topK = topK == null ? DEFAULT_TOP_K : topK;
        similarityThreshold = similarityThreshold == null ? DEFAULT_SIMILARITY_THRESHOLD : similarityThreshold;
        maxContextCharacters = maxContextCharacters == null ? DEFAULT_MAX_CONTEXT_CHARACTERS : maxContextCharacters;
        noContextMode = noContextMode == null ? NoContextMode.FIXED_MESSAGE : noContextMode;
        noContextMessage = noContextMessage == null || noContextMessage.isBlank()
                ? ChatConstants.DEFAULT_NO_CONTEXT_MESSAGE : noContextMessage;
        searchMode = searchMode == null ? SearchMode.VECTOR : searchMode;
        if (topK < 1 || topK > MAX_TOP_K) {
            throw new IllegalArgumentException("shoplab.chat.rag.top-k must be between 1 and " + MAX_TOP_K
                    + " but was " + topK);
        }
        if (similarityThreshold < 0.0 || similarityThreshold > 1.0) {
            throw new IllegalArgumentException("shoplab.chat.rag.similarity-threshold must be between 0.0 and 1.0 "
                    + "but was " + similarityThreshold);
        }
        if (maxContextCharacters < MIN_CONTEXT_CHARACTERS) {
            throw new IllegalArgumentException("shoplab.chat.rag.max-context-characters must be at least "
                    + MIN_CONTEXT_CHARACTERS + " but was " + maxContextCharacters);
        }
    }

    /** Settings without an explicit search mode: the vector search. */
    public RagProperties(Integer topK, Double similarityThreshold, Integer maxContextCharacters,
            NoContextMode noContextMode, String noContextMessage) {
        this(topK, similarityThreshold, maxContextCharacters, noContextMode, noContextMessage, null);
    }
}

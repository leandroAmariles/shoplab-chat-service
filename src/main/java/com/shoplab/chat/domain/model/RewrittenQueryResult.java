package com.shoplab.chat.domain.model;

import java.util.List;

/**
 * Raw structured output returned by {@code QueryRewriterPort} before normalization and deduplication.
 *
 * @param standaloneQuery disambiguated standalone query, may be blank if the model omitted it
 * @param variants        candidate alternative formulations
 */
public record RewrittenQueryResult(String standaloneQuery, List<String> variants) {

    public RewrittenQueryResult {
        variants = variants == null ? List.of() : List.copyOf(variants);
    }
}

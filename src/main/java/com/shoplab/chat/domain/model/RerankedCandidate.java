package com.shoplab.chat.domain.model;

/**
 * One candidate as the reranker scored it (specs/LAB-38).
 *
 * @param index position of the candidate in the list that was sent
 * @param score relevance the cross-encoder gave it; only meaningful to order the candidates of one request
 */
public record RerankedCandidate(int index, double score) {

    public RerankedCandidate {
        if (index < 0) {
            throw new IllegalArgumentException("The index of a reranked candidate must not be negative");
        }
        if (!Double.isFinite(score)) {
            throw new IllegalArgumentException("The score of a reranked candidate must be finite");
        }
    }
}

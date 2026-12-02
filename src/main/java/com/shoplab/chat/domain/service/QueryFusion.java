package com.shoplab.chat.domain.service;

import com.shoplab.chat.domain.model.ContextFragment;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reciprocal Rank Fusion and deduplication of multi-query retrieval results (specs/LAB-37, FR-006).
 * Fragments are deduplicated by their canonical identity {@code (source, position)} and ordered by RRF score
 * {@code sum(1.0 / (k + rank))}, retaining each fragment's highest individual similarity score.
 */
public final class QueryFusion {

    private QueryFusion() {
    }

    /** Canonical identity of a chunk in the knowledge base. */
    public record FragmentKey(String source, int position) implements Comparable<FragmentKey> {
        @Override
        public int compareTo(FragmentKey other) {
            int bySource = this.source.compareTo(other.source);
            return bySource != 0 ? bySource : Integer.compare(this.position, other.position);
        }
    }

    /** Fused and deduplicated fragments along with the total raw candidate count before deduplication. */
    public record FusionOutcome(List<ContextFragment> fragments, int totalCandidatesBeforeDedup) {
    }

    public static FusionOutcome fuse(List<List<ContextFragment>> rankedLists, int rrfK, int limit) {
        if (limit <= 0 || rankedLists == null || rankedLists.isEmpty()) {
            return new FusionOutcome(List.of(), 0);
        }
        int totalBefore = 0;
        Map<FragmentKey, Candidate> candidates = new LinkedHashMap<>();
        for (List<ContextFragment> list : rankedLists) {
            if (list == null || list.isEmpty()) {
                continue;
            }
            totalBefore += list.size();
            int rank = 0;
            for (ContextFragment fragment : list) {
                rank++;
                FragmentKey key = new FragmentKey(fragment.source(), fragment.position());
                Candidate candidate = candidates.computeIfAbsent(key, k -> new Candidate(k, fragment));
                candidate.addRank(rank, rrfK, fragment);
            }
        }
        Comparator<Candidate> order = Comparator
                .<Candidate>comparingDouble(c -> -c.rrfScore)
                .thenComparingInt(c -> c.bestRank)
                .thenComparing(c -> c.key);
        List<ContextFragment> fused = candidates.values().stream()
                .sorted(order)
                .limit(limit)
                .map(c -> c.bestFragment)
                .toList();
        return new FusionOutcome(fused, totalBefore);
    }

    private static final class Candidate {
        private final FragmentKey key;
        private ContextFragment bestFragment;
        private double rrfScore;
        private int bestRank = Integer.MAX_VALUE;

        private Candidate(FragmentKey key, ContextFragment initial) {
            this.key = key;
            this.bestFragment = initial;
        }

        private void addRank(int rank, int rrfK, ContextFragment fragment) {
            this.rrfScore += 1.0 / (rrfK + rank);
            if (rank < this.bestRank) {
                this.bestRank = rank;
            }
            if (fragment.score() > this.bestFragment.score()) {
                this.bestFragment = fragment;
            }
        }
    }
}

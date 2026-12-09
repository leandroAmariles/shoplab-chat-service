package com.shoplab.chat.application.usecase;

import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RetrievedContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Decides which of the candidate fragments reach the model: the ones similar enough, without repeated text, and as
 * many as fit in the character budget. Fragments go in whole or not at all, because cutting one in half changes what
 * it says.
 */
@Component
public class ContextSelector {

    private static final Logger LOG = LoggerFactory.getLogger(ContextSelector.class);

    /**
     * The fragments of a search that may have lost one of its two branches (specs/LAB-35). When the embedding model
     * was unavailable the fragments carry no similarity ({@code 0.0}), so the threshold, which only means something
     * for a cosine, is not applied: the search already returned the best {@code topK} by shared terms.
     */
    public List<ContextFragment> select(RetrievedContext context, double threshold, int maxCharacters) {
        return select(context.fragments(), context.degraded() ? 0 : threshold, maxCharacters);
    }

    /**
     * The candidates that are similar enough, in the order of the search and without the character budget. It is the
     * first half of {@link #select(RetrievedContext, double, int)}, which the reranking (specs/LAB-38) needs apart: the
     * threshold is a similarity and must be applied before the candidates are reordered by a score of another scale.
     */
    public List<ContextFragment> qualify(RetrievedContext context, double threshold) {
        double lowest = context.degraded() ? 0 : threshold;
        return context.fragments().stream()
                .filter(fragment -> lowest <= 0 || fragment.score() >= lowest)
                .toList();
    }

    /**
     * @param candidates    fragments from the search, closest first
     * @param threshold     lowest similarity kept; 0 or less keeps every fragment
     * @param maxCharacters most characters of text handed over in total
     */
    public List<ContextFragment> select(List<ContextFragment> candidates, double threshold, int maxCharacters) {
        List<ContextFragment> unique = withoutRepeatedText(candidates.stream()
                .filter(fragment -> threshold <= 0 || fragment.score() >= threshold)
                .toList());
        List<ContextFragment> selected = new ArrayList<>();
        int used = 0;
        for (ContextFragment fragment : unique) {
            int length = fragment.text().length();
            if (used + length > maxCharacters) {
                if (selected.isEmpty()) {
                    LOG.warn("The closest fragment exceeds the context budget and is handed over alone: "
                            + "length={}, budget={}", length, maxCharacters);
                    selected.add(fragment);
                }
                break;
            }
            selected.add(fragment);
            used += length;
        }
        return List.copyOf(selected);
    }

    /** The same text twice (a re-ingested document, copied policies) is shown once, with the better score. */
    private List<ContextFragment> withoutRepeatedText(List<ContextFragment> fragments) {
        Map<String, ContextFragment> byText = new LinkedHashMap<>();
        for (ContextFragment fragment : fragments) {
            byText.merge(normalize(fragment.text()), fragment,
                    (kept, other) -> other.score() > kept.score() ? other : kept);
        }
        return List.copyOf(byText.values());
    }

    private String normalize(String text) {
        return text.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
}

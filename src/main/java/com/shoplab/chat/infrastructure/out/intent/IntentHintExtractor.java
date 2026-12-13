package com.shoplab.chat.infrastructure.out.intent;

import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.constants.IntentRoutingConstants;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Deterministic extraction of the metadata filter hints of a customer message (topic, document type, category, price
 * range, stock) for an already chosen intent, and the text helpers it shares with the rule-based classifier. The
 * hints do not depend on who chose the intent, so the rules and the model classifier use the same ones (specs/LAB-36,
 * specs/LAB-121 research R4).
 */
public final class IntentHintExtractor {

    static final List<String> ORDERED_TOPICS =
            List.of("shipping", "returns", "warranty", "payments", "privacy");

    static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");
    static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}\\s]");
    static final Pattern SPACES = Pattern.compile("\\s+");
    static final Pattern PRICE_RANGE_PATTERN = Pattern.compile(
            "\\bentre\\s+(?:r\\$|\\$|€|eur|brl)?\\s*(\\d+(?:[.,]\\d{1,2})?)\\s+"
                    + "[yea]\\s+(?:r\\$|\\$|€|eur|brl)?\\s*(\\d+(?:[.,]\\d{1,2})?)\\b");
    static final Pattern MAX_PRICE_PATTERN = Pattern.compile(
            "\\b(?:por\\s+menos\\s+de|menos\\s+de|hasta|maximo|debajo\\s+de|abaixo\\s+de|ate|under|below)"
                    + "\\s+(?:r\\$|\\$|€|eur|brl)?\\s*(\\d+(?:[.,]\\d{1,2})?)\\b");
    static final Pattern MIN_PRICE_PATTERN = Pattern.compile(
            "\\b(?:mas\\s+de|mais\\s+de|desde|minimo|acima\\s+de|por\\s+encima\\s+de|over|above)"
                    + "\\s+(?:r\\$|\\$|€|eur|brl)?\\s*(\\d+(?:[.,]\\d{1,2})?)\\b");


    static final List<String> SORTED_COURTESIES = IntentRoutingConstants.COURTESY_PREFIXES.stream()
            .sorted(Comparator.comparingInt(String::length).reversed())
            .toList();
    static final List<String> SORTED_CATEGORY_KEYS =
            IntentRoutingConstants.PRODUCT_CATEGORY_MAP.keySet().stream()
                    .sorted(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()))
                    .toList();
    /** Product terms and category words without their plural "s", so that singular and plural match (LAB-145). */
    static final Map<String, String> SINGULAR_CATEGORIES = singularCategories();

    /** The hints of {@code message} for {@code intent}, as the rule-based classifier extracts them. */
    public IntentFilterHints extract(QueryIntent intent, String message) {
        if (intent == null || message == null || message.isBlank()) {
            return IntentFilterHints.empty();
        }
        return extractHints(intent, stripLeadingCourtesies(normalizeWords(message)), normalizeForPatterns(message));
    }

    static IntentFilterHints extractHints(QueryIntent intent, String words, String rawNormalized) {
        return switch (intent) {
            case POLICY -> new IntentFilterHints(
                    extractTopics(words), extractDocumentType(words), null, null, null, null);
            case PRODUCT -> {
                PriceRange prices = extractPrices(rawNormalized);
                yield new IntentFilterHints(
                        List.of(), null, extractCategory(words), prices.min(), prices.max(), extractInStock(words));
            }
            case ORDER -> IntentFilterHints.empty();
        };
    }

    static List<String> extractTopics(String words) {
        List<String> topics = new ArrayList<>();
        for (String topic : ORDERED_TOPICS) {
            List<String> keywords = IntentRoutingConstants.TOPIC_KEYWORDS.getOrDefault(topic, List.of());
            if (containsAnyTerm(words, keywords)) {
                topics.add(topic);
            }
        }
        return List.copyOf(topics);
    }

    static String extractDocumentType(String words) {
        if (containsTerm(words, "faq")
                || containsTerm(words, "preguntas frecuentes")
                || containsTerm(words, "perguntas frequentes")) {
            return "faq";
        }
        if (containsAnyTerm(words, List.of("politica", "politicas", "plazo", "plazos", "prazo",
                "condiciones", "reembolso", "garantia"))) {
            return "policy";
        }
        return null;
    }

    static String extractCategory(String words) {
        String singularWords = singularize(words);
        for (Map.Entry<String, String> category : SINGULAR_CATEGORIES.entrySet()) {
            if (containsTerm(singularWords, category.getKey())) {
                return category.getValue();
            }
        }
        return null;
    }

    static Map<String, String> singularCategories() {
        Map<String, String> categories = new LinkedHashMap<>();
        for (String key : SORTED_CATEGORY_KEYS) {
            categories.putIfAbsent(singularize(key), IntentRoutingConstants.PRODUCT_CATEGORY_MAP.get(key));
        }
        return Collections.unmodifiableMap(categories);
    }

    /** Drops the plural "s" of every word longer than three letters: "sillas" and "silla" become the same word. */
    static String singularize(String words) {
        StringBuilder singular = new StringBuilder(words.length());
        for (String word : words.split(" ")) {
            if (!singular.isEmpty()) {
                singular.append(' ');
            }
            boolean plural = word.length() > 3 && word.endsWith("s");
            singular.append(plural ? word.substring(0, word.length() - 1) : word);
        }
        return singular.toString();
    }

    static Boolean extractInStock(String words) {
        if (containsAnyTerm(words, List.of("sin stock", "agotado", "agotados", "esgotado", "fora de estoque"))) {
            return Boolean.FALSE;
        }
        if (containsAnyTerm(words, List.of(
                "en stock", "hay stock", "con stock", "disponible", "disponibles", "em estoque", "disponivel"))) {
            return Boolean.TRUE;
        }
        return null;
    }

    static PriceRange extractPrices(String rawNormalized) {
        BigDecimal minPrice = null;
        BigDecimal maxPrice = null;

        Matcher rangeMatcher = PRICE_RANGE_PATTERN.matcher(rawNormalized);
        if (rangeMatcher.find()) {
            minPrice = parseDecimal(rangeMatcher.group(1));
            maxPrice = parseDecimal(rangeMatcher.group(2));
        } else {
            Matcher maxMatcher = MAX_PRICE_PATTERN.matcher(rawNormalized);
            if (maxMatcher.find()) {
                maxPrice = parseDecimal(maxMatcher.group(1));
            }
            Matcher minMatcher = MIN_PRICE_PATTERN.matcher(rawNormalized);
            if (minMatcher.find()) {
                minPrice = parseDecimal(minMatcher.group(1));
            }
        }
        if (minPrice != null && minPrice.compareTo(BigDecimal.ZERO) < 0) {
            minPrice = null;
        }
        if (maxPrice != null && maxPrice.compareTo(BigDecimal.ZERO) < 0) {
            maxPrice = null;
        }
        if (minPrice != null && maxPrice != null && minPrice.compareTo(maxPrice) > 0) {
            return new PriceRange(null, null);
        }
        return new PriceRange(minPrice, maxPrice);
    }

    static BigDecimal parseDecimal(String raw) {
        try {
            return new BigDecimal(raw.replace(',', '.'));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static int countMatches(String words, List<String> terms) {
        int count = 0;
        for (String term : terms) {
            if (containsTerm(words, term.trim())) {
                count++;
            }
        }
        return count;
    }

    static boolean containsAnyTerm(String words, List<String> terms) {
        for (String term : terms) {
            if (containsTerm(words, term.trim())) {
                return true;
            }
        }
        return false;
    }

    static boolean containsTerm(String words, String term) {
        if (term.isEmpty()) {
            return false;
        }
        int start = 0;
        while ((start = words.indexOf(term, start)) >= 0) {
            boolean leftOk = start == 0 || words.charAt(start - 1) == ' ';
            int end = start + term.length();
            boolean rightOk = end == words.length() || words.charAt(end) == ' ';
            if (leftOk && rightOk) {
                return true;
            }
            start++;
        }
        return false;
    }

    static String stripLeadingCourtesies(String words) {
        String current = words;
        boolean changed = true;
        while (changed && !current.isEmpty()) {
            changed = false;
            for (String prefix : SORTED_COURTESIES) {
                if (current.equals(prefix)) {
                    return "";
                }
                if (current.startsWith(prefix + " ")) {
                    current = current.substring(prefix.length() + 1).trim();
                    changed = true;
                    break;
                }
            }
        }
        return current;
    }

    static String normalizeWords(String text) {
        String plain = stripDiacritics(text).toLowerCase(Locale.ROOT);
        String cleaned = NON_WORD.matcher(plain).replaceAll(" ");
        return SPACES.matcher(cleaned).replaceAll(" ").trim();
    }

    static String normalizeForPatterns(String text) {
        String plain = stripDiacritics(text).toLowerCase(Locale.ROOT);
        return SPACES.matcher(plain).replaceAll(" ").trim();
    }

    static String stripDiacritics(String text) {
        return DIACRITICS.matcher(Normalizer.normalize(text, Normalizer.Form.NFD)).replaceAll("");
    }

    record PriceRange(BigDecimal min, BigDecimal max) {
        boolean hasAny() {
            return min != null || max != null;
        }
    }
}

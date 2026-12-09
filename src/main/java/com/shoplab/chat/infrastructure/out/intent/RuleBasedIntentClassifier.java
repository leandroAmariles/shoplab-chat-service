package com.shoplab.chat.infrastructure.out.intent;

import com.shoplab.chat.application.port.out.IntentClassifierPort;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.constants.IntentRoutingConstants;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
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
import reactor.core.publisher.Mono;

/**
 * Deterministic bilingual (es/pt) rule-based intent classifier running purely on CPU (specs/LAB-36).
 */
public class RuleBasedIntentClassifier implements IntentClassifierPort {

    private static final double FOLLOW_UP_INHERITED_CONFIDENCE = 0.75;
    private static final double MIN_STANDALONE_CONFIDENCE = 0.60;
    private static final List<String> ORDERED_TOPICS =
            List.of("shipping", "returns", "warranty", "payments", "privacy");
    private static final List<String> POLICY_DISAMBIGUATION_TERMS = List.of(
            "devolver", "devolucion", "devoluciones", "devolucao", "reembolso", "reembolsos",
            "estorno", "garantia", "politica", "politicas", "plazo", "plazos", "prazo",
            "cuotas", "parcelamento", "privacidad", "privacidade");
    private static final List<String> SHOPPING_INTENT_TERMS = List.of(
            "busco", "estoy buscando", "quiero comprar", "necesito comprar", "procuro",
            "quero comprar", "recomiendame", "en stock", "hay stock", "em estoque",
            "disponible", "disponibles", "por menos de", "menos de", "mas baratos", "mas baratas",
            "economico", "catalogo");

    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");
    private static final Pattern NON_WORD = Pattern.compile("[^\\p{L}\\p{N}\\s]");
    private static final Pattern SPACES = Pattern.compile("\\s+");
    private static final Pattern ORDER_CODE_PATTERN =
            Pattern.compile("#\\d{3,}|\\bord[-_ ]?\\d{3,}\\b|\\bpedido\\s+(?:numero\\s+|nro\\s+|#)?\\d+\\b");
    private static final Pattern PRICE_RANGE_PATTERN = Pattern.compile(
            "\\bentre\\s+(?:r\\$|\\$|€|eur|brl)?\\s*(\\d+(?:[.,]\\d{1,2})?)\\s+"
                    + "[yea]\\s+(?:r\\$|\\$|€|eur|brl)?\\s*(\\d+(?:[.,]\\d{1,2})?)\\b");
    private static final Pattern MAX_PRICE_PATTERN = Pattern.compile(
            "\\b(?:por\\s+menos\\s+de|menos\\s+de|hasta|maximo|debajo\\s+de|abaixo\\s+de|ate|under|below)"
                    + "\\s+(?:r\\$|\\$|€|eur|brl)?\\s*(\\d+(?:[.,]\\d{1,2})?)\\b");
    private static final Pattern MIN_PRICE_PATTERN = Pattern.compile(
            "\\b(?:mas\\s+de|mais\\s+de|desde|minimo|acima\\s+de|por\\s+encima\\s+de|over|above)"
                    + "\\s+(?:r\\$|\\$|€|eur|brl)?\\s*(\\d+(?:[.,]\\d{1,2})?)\\b");

    private static final List<String> SORTED_COURTESIES = IntentRoutingConstants.COURTESY_PREFIXES.stream()
            .sorted(Comparator.comparingInt(String::length).reversed())
            .toList();
    private static final List<String> SORTED_CATEGORY_KEYS =
            IntentRoutingConstants.PRODUCT_CATEGORY_MAP.keySet().stream()
                    .sorted(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()))
                    .toList();
    /** Product terms and category words without their plural "s", so that singular and plural match (LAB-145). */
    private static final List<String> SINGULAR_PRODUCT_TERMS = IntentRoutingConstants.PRODUCT_STRONG_PHRASES.stream()
            .map(term -> singularize(term.trim()))
            .distinct()
            .toList();
    private static final Map<String, String> SINGULAR_CATEGORIES = singularCategories();

    @Override
    public Mono<IntentClassification> classify(IntentClassificationRequest request) {
        return Mono.fromSupplier(() -> classifySync(request));
    }

    private IntentClassification classifySync(IntentClassificationRequest request) {
        if (request == null || request.message() == null || request.message().isBlank()) {
            return lowConfidenceFallback();
        }
        String rawNormalized = normalizeForPatterns(request.message());
        String strippedWords = stripLeadingCourtesies(normalizeWords(request.message()));
        if (strippedWords.isEmpty()) {
            return lowConfidenceFallback();
        }

        double orderScore = scoreOrder(strippedWords, rawNormalized);
        double policyScore = scorePolicy(strippedWords);
        double productScore = scoreProduct(strippedWords, rawNormalized);

        boolean hasPolicyDisambiguation = containsAnyTerm(strippedWords, POLICY_DISAMBIGUATION_TERMS);
        boolean hasExplicitShopping = containsAnyTerm(strippedWords, SHOPPING_INTENT_TERMS);
        if (hasPolicyDisambiguation && !hasExplicitShopping && orderScore < 0.70) {
            policyScore = Math.max(policyScore, 0.85);
            productScore = Math.min(productScore, 0.25);
        }

        QueryIntent winner = selectWinner(orderScore, policyScore, productScore);
        double bestScore = Math.min(1.0, Math.max(orderScore, Math.max(policyScore, productScore)));

        if (bestScore < MIN_STANDALONE_CONFIDENCE) {
            if (request.shortFollowUp() && request.previousIntent() != null) {
                QueryIntent inherited = request.previousIntent();
                IntentFilterHints followUpHints = extractHints(inherited, strippedWords, rawNormalized);
                return new IntentClassification(inherited, FOLLOW_UP_INHERITED_CONFIDENCE,
                        IntentRoutingConstants.RULE_BASED_CLASSIFIER_ID, IntentFallbackReason.NONE, followUpHints);
            }
            return lowConfidenceFallback();
        }

        IntentFilterHints hints = extractHints(winner, strippedWords, rawNormalized);
        return new IntentClassification(winner, bestScore, IntentRoutingConstants.RULE_BASED_CLASSIFIER_ID,
                IntentFallbackReason.NONE, hints);
    }

    private static IntentClassification lowConfidenceFallback() {
        return new IntentClassification(QueryIntent.POLICY, 0.0, IntentRoutingConstants.RULE_BASED_CLASSIFIER_ID,
                IntentFallbackReason.LOW_CONFIDENCE, IntentFilterHints.empty());
    }

    private static double scoreOrder(String words, String rawNormalized) {
        int matches = countMatches(words, IntentRoutingConstants.ORDER_STRONG_PHRASES);
        double score = matches > 0 ? 0.65 + (matches - 1) * 0.20 : 0.0;
        if (ORDER_CODE_PATTERN.matcher(rawNormalized).find()) {
            score = Math.max(score + 0.35, 0.80);
        }
        return Math.min(1.0, score);
    }

    private static double scorePolicy(String words) {
        int phraseMatches = countMatches(words, IntentRoutingConstants.POLICY_STRONG_PHRASES);
        double score = phraseMatches > 0 ? 0.65 + (phraseMatches - 1) * 0.15 : 0.0;
        int topicMatches = 0;
        for (String topic : ORDERED_TOPICS) {
            if ("shipping".equals(topic) && containsAnyTerm(words, List.of("rastrear", "rastreamento"))) {
                continue;
            }
            if (containsAnyTerm(words, IntentRoutingConstants.TOPIC_KEYWORDS.getOrDefault(topic, List.of()))) {
                topicMatches++;
            }
        }
        if (topicMatches > 0) {
            score = Math.max(score, 0.65 + (topicMatches - 1) * 0.15);
        }
        return Math.min(1.0, score);
    }

    private static double scoreProduct(String words, String rawNormalized) {
        int strongMatches = countMatches(singularize(words), SINGULAR_PRODUCT_TERMS);
        double score = strongMatches > 0 ? 0.65 + (strongMatches - 1) * 0.15 : 0.0;
        if (containsAnyTerm(words, IntentRoutingConstants.PRODUCT_SALES_PHRASES)) {
            score = Math.max(score, 0.65);
        }
        if (extractCategory(words) != null) {
            score = Math.max(score, 0.70);
        }
        if (extractPrices(rawNormalized).hasAny() || extractInStock(words) != null) {
            score = Math.max(score + 0.20, 0.65);
        }
        return Math.min(1.0, score);
    }

    private static QueryIntent selectWinner(double orderScore, double policyScore, double productScore) {
        if (orderScore >= policyScore && orderScore >= productScore) {
            return QueryIntent.ORDER;
        }
        if (productScore > policyScore) {
            return QueryIntent.PRODUCT;
        }
        return QueryIntent.POLICY;
    }

    private static IntentFilterHints extractHints(QueryIntent intent, String words, String rawNormalized) {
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

    private static List<String> extractTopics(String words) {
        List<String> topics = new ArrayList<>();
        for (String topic : ORDERED_TOPICS) {
            List<String> keywords = IntentRoutingConstants.TOPIC_KEYWORDS.getOrDefault(topic, List.of());
            if (containsAnyTerm(words, keywords)) {
                topics.add(topic);
            }
        }
        return List.copyOf(topics);
    }

    private static String extractDocumentType(String words) {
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

    private static String extractCategory(String words) {
        String singularWords = singularize(words);
        for (Map.Entry<String, String> category : SINGULAR_CATEGORIES.entrySet()) {
            if (containsTerm(singularWords, category.getKey())) {
                return category.getValue();
            }
        }
        return null;
    }

    private static Map<String, String> singularCategories() {
        Map<String, String> categories = new LinkedHashMap<>();
        for (String key : SORTED_CATEGORY_KEYS) {
            categories.putIfAbsent(singularize(key), IntentRoutingConstants.PRODUCT_CATEGORY_MAP.get(key));
        }
        return Collections.unmodifiableMap(categories);
    }

    /** Drops the plural "s" of every word longer than three letters: "sillas" and "silla" become the same word. */
    private static String singularize(String words) {
        StringBuilder singular = new StringBuilder(words.length());
        for (String word : words.split(" ")) {
            if (singular.length() > 0) {
                singular.append(' ');
            }
            boolean plural = word.length() > 3 && word.endsWith("s");
            singular.append(plural ? word.substring(0, word.length() - 1) : word);
        }
        return singular.toString();
    }

    private static Boolean extractInStock(String words) {
        if (containsAnyTerm(words, List.of("sin stock", "agotado", "agotados", "esgotado", "fora de estoque"))) {
            return Boolean.FALSE;
        }
        if (containsAnyTerm(words, List.of(
                "en stock", "hay stock", "con stock", "disponible", "disponibles", "em estoque", "disponivel"))) {
            return Boolean.TRUE;
        }
        return null;
    }

    private static PriceRange extractPrices(String rawNormalized) {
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

    private static BigDecimal parseDecimal(String raw) {
        try {
            return new BigDecimal(raw.replace(',', '.'));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static int countMatches(String words, List<String> terms) {
        int count = 0;
        for (String term : terms) {
            if (containsTerm(words, term.trim())) {
                count++;
            }
        }
        return count;
    }

    private static boolean containsAnyTerm(String words, List<String> terms) {
        for (String term : terms) {
            if (containsTerm(words, term.trim())) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsTerm(String words, String term) {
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

    private static String stripLeadingCourtesies(String words) {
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

    private static String normalizeWords(String text) {
        String plain = stripDiacritics(text).toLowerCase(Locale.ROOT);
        String cleaned = NON_WORD.matcher(plain).replaceAll(" ");
        return SPACES.matcher(cleaned).replaceAll(" ").trim();
    }

    private static String normalizeForPatterns(String text) {
        String plain = stripDiacritics(text).toLowerCase(Locale.ROOT);
        return SPACES.matcher(plain).replaceAll(" ").trim();
    }

    private static String stripDiacritics(String text) {
        return DIACRITICS.matcher(Normalizer.normalize(text, Normalizer.Form.NFD)).replaceAll("");
    }

    private record PriceRange(BigDecimal min, BigDecimal max) {
        boolean hasAny() {
            return min != null || max != null;
        }
    }
}

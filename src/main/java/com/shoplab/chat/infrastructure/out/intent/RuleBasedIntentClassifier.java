package com.shoplab.chat.infrastructure.out.intent;

import static com.shoplab.chat.infrastructure.out.intent.IntentHintExtractor.containsAnyTerm;
import static com.shoplab.chat.infrastructure.out.intent.IntentHintExtractor.countMatches;
import static com.shoplab.chat.infrastructure.out.intent.IntentHintExtractor.extractCategory;
import static com.shoplab.chat.infrastructure.out.intent.IntentHintExtractor.extractHints;
import static com.shoplab.chat.infrastructure.out.intent.IntentHintExtractor.ORDERED_TOPICS;
import static com.shoplab.chat.infrastructure.out.intent.IntentHintExtractor.extractInStock;
import static com.shoplab.chat.infrastructure.out.intent.IntentHintExtractor.extractPrices;
import static com.shoplab.chat.infrastructure.out.intent.IntentHintExtractor.normalizeForPatterns;
import static com.shoplab.chat.infrastructure.out.intent.IntentHintExtractor.normalizeWords;
import static com.shoplab.chat.infrastructure.out.intent.IntentHintExtractor.singularize;
import static com.shoplab.chat.infrastructure.out.intent.IntentHintExtractor.stripLeadingCourtesies;

import com.shoplab.chat.application.port.out.IntentClassifierPort;
import com.shoplab.chat.domain.model.IntentClassification;
import com.shoplab.chat.domain.model.IntentClassificationRequest;
import com.shoplab.chat.domain.model.IntentFilterHints;
import com.shoplab.chat.domain.model.constants.IntentRoutingConstants;
import com.shoplab.chat.domain.model.enums.IntentFallbackReason;
import com.shoplab.chat.domain.model.enums.QueryIntent;
import java.util.List;
import java.util.regex.Pattern;
import reactor.core.publisher.Mono;

/**
 * Deterministic bilingual (es/pt) rule-based intent classifier running purely on CPU (specs/LAB-36).
 */
public class RuleBasedIntentClassifier implements IntentClassifierPort {

    private static final double MIN_STANDALONE_CONFIDENCE = 0.60;
    private static final List<String> POLICY_DISAMBIGUATION_TERMS = List.of(
            "devolver", "devolucion", "devoluciones", "devolucao", "reembolso", "reembolsos",
            "estorno", "garantia", "politica", "politicas", "plazo", "plazos", "prazo",
            "cuotas", "parcelamento", "privacidad", "privacidade");
    private static final List<String> SHOPPING_INTENT_TERMS = List.of(
            "busco", "estoy buscando", "quiero comprar", "necesito comprar", "procuro",
            "quero comprar", "recomiendame", "en stock", "hay stock", "em estoque",
            "disponible", "disponibles", "por menos de", "menos de", "mas baratos", "mas baratas",
            "economico", "catalogo");

    private static final Pattern ORDER_CODE_PATTERN =
            Pattern.compile("#\\d{3,}|\\bord[-_ ]?\\d{3,}\\b|\\bpedido\\s+(?:numero\\s+|nro\\s+|#)?\\d+\\b");
    private static final List<String> SINGULAR_PRODUCT_TERMS = IntentRoutingConstants.PRODUCT_STRONG_PHRASES.stream()
            .map(term -> singularize(term.trim()))
            .distinct()
            .toList();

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
                return new IntentClassification(inherited, IntentRoutingConstants.FOLLOW_UP_INHERITED_CONFIDENCE,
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
}

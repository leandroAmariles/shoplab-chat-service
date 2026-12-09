package com.shoplab.chat.domain.model.constants;

import java.util.Set;

public final class ChatConstants {

    /** How the source of a fragment starts when it is a product of the catalog and not a document. */
    public static final String CATALOG_SOURCE_PREFIX = "catalog:";

    public static final String SOURCES_EVENT = "sources";
    public static final String TOKEN_EVENT = "token";
    public static final String DONE_EVENT = "done";
    public static final String ERROR_EVENT = "error";

    public static final String FIRST_TOKEN_METRIC = "shoplab.chat.first.token";
    public static final String RESPONSE_METRIC = "shoplab.chat.response";
    public static final String OUTCOME_TAG = "outcome";
    public static final String CONTEXT_RETRIEVAL_METRIC = "shoplab.chat.context.retrieval";
    public static final String CONTEXT_FRAGMENTS_METRIC = "shoplab.chat.context.fragments";
    public static final String CITATIONS_METRIC = "shoplab.chat.citations";
    public static final String HISTORY_MESSAGES_METRIC = "shoplab.chat.history.messages";
    public static final String HISTORY_TRIMMED_METRIC = "shoplab.chat.history.trimmed";
    public static final String MEMORY_FAILURES_METRIC = "shoplab.chat.memory.failures";
    public static final String OPERATION_TAG = "operation";
    public static final String TURNS_METRIC = "shoplab.chat.turns";
    public static final String KIND_TAG = "kind";
    public static final String RETRIEVAL_SEARCH_METRIC = "shoplab.chat.retrieval.search";
    public static final String MODE_TAG = "mode";
    public static final String DEGRADED_TAG = "degraded";
    public static final String FEEDBACK_METRIC = "shoplab.chat.feedback";
    public static final String FEEDBACK_PROMOTED_METRIC = "shoplab.chat.feedback.promoted";
    public static final String RATING_TAG = "rating";
    public static final String INTENT_CLASSIFICATIONS_METRIC = "shoplab.chat.intent.classifications";
    public static final String INTENT_FILTER_RELAXATIONS_METRIC = "shoplab.chat.intent.filter.relaxations";
    public static final String INTENT_CLASSIFICATION_DURATION_METRIC = "shoplab.chat.intent.classification.duration";
    public static final String INTENT_CLASSIFIER_CALLS_METRIC = "shoplab.chat.intent.classifier.calls";
    public static final String RESULT_TAG = "result";
    public static final String INTENT_TAG = "intent";
    public static final String CLASSIFIER_TAG = "classifier";
    public static final String QUERY_REWRITE_DURATION_METRIC = "shoplab.chat.query.rewrite.duration";
    public static final String QUERY_REWRITE_METRIC = "shoplab.chat.query.rewrite";
    public static final String QUERY_REWRITE_QUERIES_METRIC = "shoplab.chat.query.rewrite.queries";
    public static final String MULTI_QUERY_BEFORE_DEDUP_METRIC = "shoplab.chat.multiquery.candidates.before";
    public static final String MULTI_QUERY_AFTER_DEDUP_METRIC = "shoplab.chat.multiquery.candidates.after";
    public static final String MULTI_QUERY_PARTIAL_FAILURES_METRIC = "shoplab.chat.multiquery.partial.failures";
    public static final String RERANK_DURATION_METRIC = "shoplab.chat.rerank.duration";
    public static final String RERANK_CANDIDATES_METRIC = "shoplab.chat.rerank.candidates";
    public static final String RERANK_DELIVERED_METRIC = "shoplab.chat.rerank.delivered";

    /** Longest text the knowledge base is searched with when a follow-up adds the previous question. */
    public static final int FOLLOW_UP_QUERY_MAX_CHARACTERS = 2000;

    /** A message of at most this many words that opens as a continuation is a short follow-up (specs/LAB-36). */
    public static final int SHORT_FOLLOW_UP_MAX_WORDS = 6;

    /** First words, without accents of the opening mark, that continue the previous question ("¿y más baratas?"). */
    public static final Set<String> FOLLOW_UP_OPENERS = Set.of("y", "e", "tambien", "también", "entonces", "pero",
            "and", "mas", "más");

    public static final String QUERY_PLACEHOLDER = "{query}";
    public static final String CONTEXT_PLACEHOLDER = "{context}";

    public static final String DEFAULT_NO_CONTEXT_MESSAGE =
            "No encontré información sobre ese tema en la base de conocimiento de ShopLab. Puedes reformular tu "
            + "pregunta o contactar con la tienda.";

    private ChatConstants() {
    }
}

package com.shoplab.chat.domain.model.enums;

import java.util.Arrays;
import java.util.Optional;

/**
 * The five classes {@code ml-service} predicts (LAB-117, LAB-120). Three of them have a retrieval filter in LAB-36;
 * {@link #ESCALADO} and {@link #CHARLA} have none, so the chat searches those turns without an intent filter
 * (specs/LAB-121, research R3).
 */
public enum ModelIntentClass {
    POLITICA("politica", QueryIntent.POLICY),
    PRODUCTO("producto", QueryIntent.PRODUCT),
    PEDIDO("pedido", QueryIntent.ORDER),
    ESCALADO("escalado", null),
    CHARLA("charla", null);

    private final String externalValue;
    private final QueryIntent queryIntent;

    ModelIntentClass(String externalValue, QueryIntent queryIntent) {
        this.externalValue = externalValue;
        this.queryIntent = queryIntent;
    }

    /** The name the {@code ml-service} contract uses for this class. */
    public String externalValue() {
        return externalValue;
    }

    /** The class named {@code value} in the contract (exact, lower case), or empty for anything else. */
    public static Optional<ModelIntentClass> fromExternalValue(String value) {
        return Arrays.stream(values()).filter(candidate -> candidate.externalValue.equals(value)).findFirst();
    }

    /** The retrieval intent this class is routed with, or empty when it has no metadata filter. */
    public Optional<QueryIntent> toQueryIntent() {
        return Optional.ofNullable(queryIntent);
    }
}

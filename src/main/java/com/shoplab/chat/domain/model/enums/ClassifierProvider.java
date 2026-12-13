package com.shoplab.chat.domain.model.enums;

/**
 * Which classifier decides the intent of a turn, chosen by {@code shoplab.chat.intent-routing.classifier}
 * (specs/LAB-121, research R7). The configuration binder converts the value; any other one stops the start.
 */
public enum ClassifierProvider {
    RULES,
    MODEL
}

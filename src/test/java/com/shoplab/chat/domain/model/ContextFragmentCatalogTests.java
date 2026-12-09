package com.shoplab.chat.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ContextFragmentCatalogTests {

    private static ContextFragment from(String source) {
        return new ContextFragment(source, "A title", "", 0, "Some text", 0.5);
    }

    @Test
    void aFragmentOfTheCatalogIsAProduct() {
        assertThat(from("catalog:olist").isCatalogProduct()).isTrue();
    }

    @Test
    void aDocumentOfTheKnowledgeBaseIsNotAProductEvenIfItsNameSpeaksOfTheCatalog() {
        assertThat(from("returns.md").isCatalogProduct()).isFalse();
        assertThat(from("catalog-policy.md").isCatalogProduct()).isFalse();
    }
}

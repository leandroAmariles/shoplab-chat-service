package com.shoplab.chat.infrastructure.out.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import com.shoplab.chat.config.RetrievalClientConfig;
import com.shoplab.chat.config.RetrievalClientProperties;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.enums.SearchMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.cloud.contract.stubrunner.junit.StubRunnerExtension;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;

/**
 * Consumer contract tests of the hybrid search of {@code chat -> retrieval-service} with the stubs the service
 * publishes (specs/LAB-35, contracts/chat-client.md): the request asks for {@code searchMode=HYBRID} and the client
 * reads the hybrid fields of the answer, {@code degraded} included.
 */
class HttpKnowledgeSearchClientHybridContractTests {

    private static final String GROUP_ID = "com.shoplab";
    private static final String ARTIFACT_ID = "shoplab-retrieval-service";

    @RegisterExtension
    static final StubRunnerExtension STUB_RUNNER = new StubRunnerExtension()
            // The stubs jar is a test dependency of the POM, which is where its version is pinned.
            .downloadStub(GROUP_ID, ARTIFACT_ID)
            .stubsMode(StubRunnerProperties.StubsMode.CLASSPATH);

    private HttpKnowledgeSearchClient client() {
        int port = STUB_RUNNER.findStubUrl(GROUP_ID, ARTIFACT_ID).getPort();
        var properties = new RetrievalClientProperties("http://localhost:" + port, null);
        return new HttpKnowledgeSearchClient(
                new RetrievalClientConfig().retrievalSearchApi(WebClient.builder(), properties), properties.timeout());
    }

    @Test
    void readsTheFusedHybridContextFromTheRetrievalStub() {
        StepVerifier.create(client().retrieveContext("boleto bancario", 3, null, SearchMode.HYBRID))
                .assertNext(context -> {
                    assertThat(context.mode()).isEqualTo(SearchMode.HYBRID);
                    assertThat(context.degraded()).isFalse();
                    assertThat(context.vectorCandidates()).isEqualTo(4);
                    assertThat(context.lexicalCandidates()).isEqualTo(2);
                    assertThat(context.fragments()).hasSize(1);
                    ContextFragment fragment = context.fragments().getFirst();
                    assertThat(fragment.source()).isEqualTo("payments-03-boleto-and-vouchers.md");
                    assertThat(fragment.title()).isEqualTo("Boleto y vales");
                    assertThat(fragment.section()).isEqualTo("Vencimiento");
                    // The score the thresholds read stays the cosine one, not the fused one.
                    assertThat(fragment.score()).isEqualTo(0.81);
                    assertThat(fragment.text()).contains("3 días corridos");
                })
                .verifyComplete();
    }

    @Test
    void readsADegradedAnswerFromTheFullTextBranchAlone() {
        StepVerifier.create(client().retrieveContext("boleto vencido", 5, null, SearchMode.HYBRID))
                .assertNext(context -> {
                    assertThat(context.mode()).isEqualTo(SearchMode.HYBRID);
                    assertThat(context.degraded()).isTrue();
                    assertThat(context.vectorCandidates()).isZero();
                    assertThat(context.lexicalCandidates()).isEqualTo(1);
                    assertThat(context.fragments()).hasSize(1);
                    assertThat(context.fragments().getFirst().score()).isZero();
                })
                .verifyComplete();
    }
}

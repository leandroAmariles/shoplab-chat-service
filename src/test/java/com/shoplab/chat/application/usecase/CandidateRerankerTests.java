package com.shoplab.chat.application.usecase;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.application.port.out.RerankerPort;
import com.shoplab.chat.config.RerankProperties;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RerankOutcome;
import com.shoplab.chat.domain.model.RerankedCandidate;
import com.shoplab.chat.domain.model.enums.RerankFallbackReason;
import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Mono;

/** The policy of the reranking step: the best finalTopK in the reranker's order, or the order of the search. */
@ExtendWith(OutputCaptureExtension.class)
class CandidateRerankerTests {

    private RerankerPort reranker;
    private ChatMetricsPort metrics;
    private CandidateReranker candidateReranker;

    @BeforeEach
    void setUp() {
        reranker = mock(RerankerPort.class);
        metrics = mock(ChatMetricsPort.class);
        candidateReranker = new CandidateReranker(reranker,
                new RerankProperties(true, 20, 3, Duration.ofMillis(200), null), metrics);
    }

    private static List<ContextFragment> candidates(int count) {
        return IntStream.range(0, count)
                .mapToObj(index -> new ContextFragment("doc-" + index + ".md", "Doc " + index, "", index,
                        "texto " + index, 0.9 - index * 0.01))
                .toList();
    }

    private static List<String> sources(RerankOutcome outcome) {
        return outcome.fragments().stream().map(ContextFragment::source).toList();
    }

    private void rankingIs(RerankedCandidate... ranking) {
        when(reranker.rerank(any(), any(), anyInt())).thenReturn(Mono.just(List.of(ranking)));
    }

    @Test
    void keepsTheBestOnesInTheOrderTheRerankerGives() {
        rankingIs(new RerankedCandidate(7, 9.1), new RerankedCandidate(2, 4.0), new RerankedCandidate(0, 1.5));

        RerankOutcome outcome = candidateReranker.rerank("¿plazo del boleto?", candidates(10)).block();

        assertThat(sources(outcome)).containsExactly("doc-7.md", "doc-2.md", "doc-0.md");
        assertThat(outcome.reranked()).isTrue();
        assertThat(outcome.fallbackReason()).isNull();
        assertThat(outcome.sent()).isEqualTo(10);
        verify(metrics).recordRerank(any(), eq(null), eq(10), eq(3));
    }

    @Test
    void sendsTheQuestionTheCandidatesInOrderAndAsManyAsItKeeps() {
        List<ContextFragment> candidates = candidates(10);
        rankingIs(new RerankedCandidate(0, 1.0));

        candidateReranker.rerank("la pregunta original", candidates).block();

        verify(reranker, times(1)).rerank("la pregunta original", candidates, 3);
    }

    @Test
    void aShorterListIsAllDeliveredReranked() {
        rankingIs(new RerankedCandidate(1, 3.0), new RerankedCandidate(0, 2.0));

        RerankOutcome outcome = candidateReranker.rerank("q", candidates(2)).block();

        assertThat(sources(outcome)).containsExactly("doc-1.md", "doc-0.md");
        verify(reranker).rerank(any(), any(), eq(2));
    }

    @Test
    void anotherNumberToKeepOverridesTheConfiguredOne() {
        rankingIs(new RerankedCandidate(4, 3.0));

        candidateReranker.rerank("q", candidates(10), 1).block();

        verify(reranker).rerank(any(), any(), eq(1));
    }

    @Test
    void withoutCandidatesTheRerankerIsNotCalled() {
        RerankOutcome outcome = candidateReranker.rerank("q", List.of()).block();

        assertThat(outcome.fragments()).isEmpty();
        assertThat(outcome.sent()).isZero();
        verify(reranker, never()).rerank(any(), any(), anyInt());
        verify(metrics, never()).recordRerank(any(), any(), anyInt(), anyInt());
    }

    @Test
    void aSlowRerankerCostsTheTimeoutAndTheOrderOfTheSearchIsKept() {
        when(reranker.rerank(any(), any(), anyInt())).thenReturn(Mono.never());
        candidateReranker = new CandidateReranker(reranker,
                new RerankProperties(true, 20, 3, Duration.ofMillis(50), null), metrics);

        RerankOutcome outcome = candidateReranker.rerank("q", candidates(10)).block(Duration.ofSeconds(2));

        assertThat(outcome.fallbackReason()).isEqualTo(RerankFallbackReason.TIMEOUT);
        assertThat(sources(outcome)).containsExactly("doc-0.md", "doc-1.md", "doc-2.md");
        assertThat(outcome.elapsed()).isGreaterThanOrEqualTo(Duration.ofMillis(40));
        verify(metrics).recordRerank(any(), eq(RerankFallbackReason.TIMEOUT), eq(10), eq(3));
    }

    @Test
    void aFailedCallIsUnavailableAndIsNotRetried() {
        when(reranker.rerank(any(), any(), anyInt()))
                .thenReturn(Mono.error(new java.net.ConnectException("refused")));

        RerankOutcome outcome = candidateReranker.rerank("q", candidates(10)).block();

        assertThat(outcome.fallbackReason()).isEqualTo(RerankFallbackReason.UNAVAILABLE);
        assertThat(sources(outcome)).containsExactly("doc-0.md", "doc-1.md", "doc-2.md");
        verify(reranker, times(1)).rerank(any(), any(), anyInt());
    }

    @Test
    void anAnswerThatPointsAtNoCandidateIsInvalid() {
        rankingIs(new RerankedCandidate(10, 1.0));

        assertThat(candidateReranker.rerank("q", candidates(10)).block().fallbackReason())
                .isEqualTo(RerankFallbackReason.INVALID_RESPONSE);
    }

    @Test
    void anAnswerThatRepeatsACandidateIsInvalid() {
        rankingIs(new RerankedCandidate(1, 2.0), new RerankedCandidate(1, 1.0));

        assertThat(candidateReranker.rerank("q", candidates(10)).block().fallbackReason())
                .isEqualTo(RerankFallbackReason.INVALID_RESPONSE);
    }

    @Test
    void anEmptyAnswerIsInvalid() {
        when(reranker.rerank(any(), any(), anyInt())).thenReturn(Mono.just(List.of()));

        assertThat(candidateReranker.rerank("q", candidates(10)).block().fallbackReason())
                .isEqualTo(RerankFallbackReason.INVALID_RESPONSE);
    }

    @Test
    void anAnswerWithMoreCandidatesThanAskedForIsInvalid() {
        rankingIs(new RerankedCandidate(0, 4), new RerankedCandidate(1, 3), new RerankedCandidate(2, 2),
                new RerankedCandidate(3, 1));

        assertThat(candidateReranker.rerank("q", candidates(10)).block().fallbackReason())
                .isEqualTo(RerankFallbackReason.INVALID_RESPONSE);
    }

    @Test
    void anIllegalValueRaisedWhileReadingTheAnswerIsInvalidToo() {
        when(reranker.rerank(any(), any(), anyInt())).thenReturn(Mono.error(new NumberFormatException("x")));

        assertThat(candidateReranker.rerank("q", candidates(10)).block().fallbackReason())
                .isEqualTo(RerankFallbackReason.INVALID_RESPONSE);
    }

    @Test
    void aCandidateRejectsANonFiniteScoreAndANegativeIndex() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new RerankedCandidate(0, Double.NaN))
                .isInstanceOf(IllegalArgumentException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new RerankedCandidate(-1, 1.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theFallbackLogNamesTheReasonAndCountsButNeverTheQuestionOrTheText(CapturedOutput output) {
        when(reranker.rerank(any(), any(), anyInt())).thenReturn(Mono.error(new IllegalStateException("down")));

        candidateReranker.rerank("mi número de tarjeta es 4111", candidates(10)).block();

        assertThat(output.getAll()).contains("reason=UNAVAILABLE").contains("candidates=10")
                .doesNotContain("4111").doesNotContain("texto 3");
    }
}

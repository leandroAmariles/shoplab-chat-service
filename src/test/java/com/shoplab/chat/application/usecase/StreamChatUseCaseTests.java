package com.shoplab.chat.application.usecase;

import static com.shoplab.chat.support.SmallTalkTestSupport.smallTalk;
import static com.shoplab.chat.support.ChatTestMessages.QUESTION;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.shoplab.chat.application.port.out.ChatMetricsPort;
import com.shoplab.chat.application.port.out.ChatModelPort;
import com.shoplab.chat.application.port.out.ConversationMemoryPort;
import com.shoplab.chat.application.port.out.KnowledgeContextPort;
import com.shoplab.chat.config.ChatProperties;
import com.shoplab.chat.config.MemoryProperties;
import com.shoplab.chat.config.RagProperties;
import com.shoplab.chat.domain.exception.ChatModelException;
import com.shoplab.chat.domain.exception.KnowledgeRetrievalException;
import com.shoplab.chat.domain.model.AnswerSource;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RetrievedContext;
import com.shoplab.chat.domain.model.constants.ChatConstants;
import com.shoplab.chat.domain.model.enums.CitationOutcome;
import com.shoplab.chat.domain.model.enums.ContextOutcome;
import com.shoplab.chat.domain.model.enums.NoContextMode;
import com.shoplab.chat.domain.model.ChatEvent.DoneEvent;
import com.shoplab.chat.domain.model.ChatEvent.ErrorEvent;
import com.shoplab.chat.domain.model.ChatEvent.SourcesEvent;
import com.shoplab.chat.domain.model.ChatEvent.TokenEvent;
import com.shoplab.chat.domain.model.StreamChatCommand;
import com.shoplab.chat.domain.model.enums.ChatOutcome;
import com.shoplab.chat.infrastructure.out.tracing.NoOpChatTrace;
import com.shoplab.chat.shared.exception.BusinessException;
import com.shoplab.chat.shared.exception.ExceptionUtil;
import com.shoplab.chat.shared.exception.ResponseCodeEnum;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.test.StepVerifier;
import reactor.test.publisher.TestPublisher;

@ExtendWith(OutputCaptureExtension.class)
class StreamChatUseCaseTests {

    private static final int MAX_LENGTH = 4000;

    private final ChatMetricsPort metrics = mock(ChatMetricsPort.class);

    private final KnowledgeContextPort knowledge = mock(KnowledgeContextPort.class);

    {
        when(knowledge.retrieve(any(), anyInt())).thenReturn(Mono.just(List.of()));
    }

    private final ConversationMemoryPort memory = mock(ConversationMemoryPort.class);

    private ConversationHistory history(MemoryProperties properties) {
        return new ConversationHistory(memory, new HistoryWindow(), new FollowUpQuery(), properties, metrics,
                smallTalk());
    }

    private StreamChatUseCase newUseCase(ChatModelPort model) {
        return newUseCase(model, rag(null, null));
    }

    /** The generic tests are about streaming, so without context the model still answers (mode MODEL). */
    private static RagProperties rag(Integer topK, Double threshold) {
        return new RagProperties(topK, threshold, null, NoContextMode.MODEL, null);
    }

    private StreamChatUseCase newUseCase(ChatModelPort model, RagProperties rag) {
        return new StreamChatUseCase(model, knowledge, new ContextSelector(),
                history(new MemoryProperties(null, null, null)), metrics, new ChatProperties(MAX_LENGTH), rag,
                new NoOpChatTrace(), smallTalk());
    }

    private StreamChatUseCase useCaseAnswering(Flux<String> answer) {
        ChatModelPort model = (message, history, context) -> answer;
        return newUseCase(model);
    }

    private static ContextFragment fragment(String text, double score) {
        return new ContextFragment("returns.md", "Title of returns.md", "Returns", 0, text, score);
    }

    private StreamChatCommand command(String message) {
        return new StreamChatCommand(message, "req-1");
    }

    @Test
    void emitsOneTokenPerFragmentInOrderAndThenDoneWithTheCount() {
        StreamChatUseCase useCase = useCaseAnswering(Flux.just("Ho", "la", " ", "mundo"));

        StepVerifier.create(useCase.stream(command(QUESTION)))
                .expectNext(new TokenEvent("Ho"), new TokenEvent("la"), new TokenEvent(" "),
                        new TokenEvent("mundo"))
                .expectNext(new DoneEvent(4))
                .verifyComplete();
    }

    @Test
    void concatenatingTheTokensGivesTheWholeAnswer() {
        StreamChatUseCase useCase = useCaseAnswering(Flux.just("Hola", " se", "ñor", " 😀"));

        StepVerifier.create(useCase.stream(command(QUESTION)).ofType(TokenEvent.class).map(TokenEvent::content)
                        .collectList())
                .expectNextMatches(parts -> String.join("", parts).equals("Hola señor 😀"))
                .verifyComplete();
    }

    @Test
    void anEmptyAnswerIsOnlyDoneWithZeroFragments() {
        StreamChatUseCase useCase = useCaseAnswering(Flux.empty());

        StepVerifier.create(useCase.stream(command(QUESTION)))
                .expectNext(new DoneEvent(0))
                .verifyComplete();
    }

    @Test
    void recordsTheFirstTokenOnceAndTheCompletedResponse() {
        StreamChatUseCase useCase = useCaseAnswering(Flux.just("a", "b", "c"));

        StepVerifier.create(useCase.stream(command(QUESTION))).expectNextCount(4).verifyComplete();

        verify(metrics, times(1)).recordFirstToken(any(Duration.class));
        verify(metrics, times(1)).recordResponse(eq(ChatOutcome.COMPLETED), any(Duration.class));
    }

    @Test
    void withoutFragmentsThereIsNoFirstTokenButTheResponseIsStillRecorded() {
        StreamChatUseCase useCase = useCaseAnswering(Flux.empty());

        StepVerifier.create(useCase.stream(command(QUESTION))).expectNextCount(1).verifyComplete();

        verify(metrics, never()).recordFirstToken(any(Duration.class));
        verify(metrics, times(1)).recordResponse(eq(ChatOutcome.COMPLETED), any(Duration.class));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "   ", "\n\t "})
    void rejectsAMissingOrBlankMessageWithoutCallingTheModel(String message) {
        ChatModelPort model = mock(ChatModelPort.class);
        StreamChatUseCase useCase = newUseCase(model);

        StepVerifier.create(useCase.stream(command(message)))
                .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(BusinessException.class)
                        .extracting(e -> ((BusinessException) e).getResponseCode())
                        .isEqualTo(ResponseCodeEnum.INVALID_CHAT_MESSAGE))
                .verify();

        verifyNoInteractions(model);
    }

    @Test
    void rejectsAMessageOverTheLimitWithoutCallingTheModel() {
        ChatModelPort model = mock(ChatModelPort.class);
        StreamChatUseCase useCase = newUseCase(model);

        StepVerifier.create(useCase.stream(command("x".repeat(MAX_LENGTH + 1))))
                .expectError(BusinessException.class)
                .verify();

        verifyNoInteractions(model);
        verifyNoInteractions(knowledge);
    }

    @Test
    void acceptsAMessageOfExactlyTheLimit() {
        StreamChatUseCase useCase = useCaseAnswering(Flux.just("ok"));

        StepVerifier.create(useCase.stream(command("x".repeat(MAX_LENGTH))))
                .expectNext(new TokenEvent("ok"), new DoneEvent(1))
                .verifyComplete();
    }

    @Test
    void aFailureBeforeTheFirstFragmentIsAnErrorOfTheFluxAndIsRecordedAsError() {
        StreamChatUseCase useCase = useCaseAnswering(Flux.error(
                ExceptionUtil.technical(ResponseCodeEnum.CHAT_MODEL_UNAVAILABLE, new IllegalStateException("down"))));

        StepVerifier.create(useCase.stream(command(QUESTION)))
                .expectErrorSatisfies(error -> assertThat(error).hasMessage("The chat model is not available"))
                .verify();

        verify(metrics).recordResponse(eq(ChatOutcome.ERROR), any(Duration.class));
        verify(metrics, never()).recordFirstToken(any(Duration.class));
    }

    @Test
    void aFailureAfterSomeFragmentsBecomesAFinalErrorEvent() {
        Flux<String> answer = Flux.concat(Flux.just("uno", "dos"), Flux.error(new IllegalStateException("boom")));
        StreamChatUseCase useCase = useCaseAnswering(answer);

        StepVerifier.create(useCase.stream(command(QUESTION)))
                .expectNext(new TokenEvent("uno"), new TokenEvent("dos"))
                .expectNext(new ErrorEvent(ResponseCodeEnum.CHAT_STREAM_FAILED.getCode(),
                        ResponseCodeEnum.CHAT_STREAM_FAILED.getDefaultMessage()))
                .verifyComplete();

        verify(metrics).recordResponse(eq(ChatOutcome.ERROR), any(Duration.class));
        verify(metrics, never()).recordResponse(eq(ChatOutcome.COMPLETED), any(Duration.class));
    }

    @Test
    void theErrorEventKeepsTheCodeOfATypedFailure() {
        Flux<String> answer = Flux.concat(Flux.just("uno"), Flux.error(
                ExceptionUtil.technical(ResponseCodeEnum.CHAT_MODEL_UNAVAILABLE, null)));
        StreamChatUseCase useCase = useCaseAnswering(answer);

        StepVerifier.create(useCase.stream(command(QUESTION)))
                .expectNext(new TokenEvent("uno"))
                .expectNext(new ErrorEvent(ResponseCodeEnum.CHAT_MODEL_UNAVAILABLE.getCode(),
                        ResponseCodeEnum.CHAT_MODEL_UNAVAILABLE.getDefaultMessage()))
                .verifyComplete();
    }

    @Test
    void aModelFailureBeforeTheFirstFragmentIsModelUnavailable() {
        StreamChatUseCase useCase = useCaseAnswering(Flux.error(new ChatModelException(new IllegalStateException())));

        StepVerifier.create(useCase.stream(command(QUESTION)))
                .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(ChatModelException.class)
                        .extracting(e -> ((ChatModelException) e).getResponseCode())
                        .isEqualTo(ResponseCodeEnum.CHAT_MODEL_UNAVAILABLE))
                .verify();
    }

    @Test
    void aModelFailureAfterSomeFragmentsIsAStreamFailedEvent() {
        Flux<String> answer = Flux.concat(Flux.just("uno"), Flux.error(new ChatModelException(null)));
        StreamChatUseCase useCase = useCaseAnswering(answer);

        StepVerifier.create(useCase.stream(command(QUESTION)))
                .expectNext(new TokenEvent("uno"))
                .expectNext(new ErrorEvent(ResponseCodeEnum.CHAT_STREAM_FAILED.getCode(),
                        ResponseCodeEnum.CHAT_STREAM_FAILED.getDefaultMessage()))
                .verifyComplete();
    }

    @Test
    void logsCarryTheRequestIdButNeverTheCustomerText(CapturedOutput output) {
        ChatModelPort model = mock(ChatModelPort.class);
        when(model.streamAnswer(any(), any(), any()))
                .thenReturn(Flux.concat(Flux.just("x"), Flux.error(new IllegalStateException())));
        StreamChatUseCase useCase = newUseCase(model);

        StepVerifier.create(useCase.stream(new StreamChatCommand("my-secret-order-complaint", "req-77")))
                .expectNextCount(2)
                .verifyComplete();

        assertThat(output.getOut()).contains("req-77").doesNotContain("my-secret-order-complaint");
    }

    @Test
    void cancellingTheStreamCancelsTheModelAndRecordsOneCancelledResponse() {
        Sinks.Many<String> source = Sinks.many().unicast().onBackpressureBuffer();
        AtomicBoolean modelCancelled = new AtomicBoolean();
        StreamChatUseCase useCase = useCaseAnswering(source.asFlux().doOnCancel(() -> modelCancelled.set(true)));

        StepVerifier.create(useCase.stream(command(QUESTION)))
                .then(() -> source.tryEmitNext("uno"))
                .expectNext(new TokenEvent("uno"))
                .thenCancel()
                .verify();

        assertThat(modelCancelled).isTrue();
        verify(metrics, times(1)).recordResponse(eq(ChatOutcome.CANCELLED), any(Duration.class));
        verify(metrics, never()).recordResponse(eq(ChatOutcome.COMPLETED), any(Duration.class));
        verify(metrics, never()).recordResponse(eq(ChatOutcome.ERROR), any(Duration.class));
    }

    @Test
    void cancellingLeavesTheModelWithoutSubscribersSoNoOrphanFragmentsAreProduced() {
        TestPublisher<String> model = TestPublisher.create();
        StreamChatUseCase useCase = useCaseAnswering(model.flux());

        StepVerifier.create(useCase.stream(command(QUESTION)))
                .then(() -> model.next("uno"))
                .expectNext(new TokenEvent("uno"))
                .thenCancel()
                .verify();

        model.assertCancelled();
        model.assertNoSubscribers();
    }

    @Test
    void aStreamThatAlreadyCompletedIsNotRecordedAsCancelled() {
        StreamChatUseCase useCase = useCaseAnswering(Flux.just("a"));

        StepVerifier.create(useCase.stream(command(QUESTION))).expectNextCount(2).verifyComplete();

        verify(metrics, never()).recordResponse(eq(ChatOutcome.CANCELLED), any(Duration.class));
    }

    // --- retrieval-augmented answers (LAB-22) ---

    @Test
    void asksTheKnowledgeBaseForTopKCandidatesAndHandsTheSelectedOnesToTheModel() {
        ChatModelPort model = mock(ChatModelPort.class);
        List<ContextFragment> candidates = List.of(fragment("Seven days to return.", 0.9),
                fragment("Refunds take ten days.", 0.8));
        when(knowledge.retrieve("¿Devoluciones?", 4)).thenReturn(Mono.just(candidates));
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("ok"));

        StepVerifier.create(useCaseWith(model).stream(command("¿Devoluciones?")))
                .expectNextCount(1)
                .expectNext(new TokenEvent("ok"), new DoneEvent(1))
                .verifyComplete();

        verify(model).streamAnswer("¿Devoluciones?", List.of(), candidates);
        verify(metrics).recordContext(eq(ContextOutcome.WITH_CONTEXT), eq(2), any(Duration.class));
    }

    private StreamChatUseCase useCaseWith(ChatModelPort model) {
        return newUseCase(model);
    }

    @Test
    void eachQuestionRetrievesItsOwnContextFromItsOwnText() {
        ChatModelPort model = mock(ChatModelPort.class);
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("ok"));
        StreamChatUseCase useCase = newUseCase(model);

        StepVerifier.create(useCase.stream(command("first question"))).expectNextCount(2).verifyComplete();
        StepVerifier.create(useCase.stream(command("second question"))).expectNextCount(2).verifyComplete();

        verify(knowledge, times(1)).retrieve("first question", 4);
        verify(knowledge, times(1)).retrieve("second question", 4);
    }

    @Test
    void usesTheConfiguredTopKAndDropsFragmentsBelowTheThreshold() {
        ChatModelPort model = mock(ChatModelPort.class);
        ContextFragment close = fragment("Close fragment.", 0.8);
        when(knowledge.retrieve("q", 2)).thenReturn(Mono.just(List.of(close, fragment("Far fragment.", 0.3))));
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("ok"));
        StreamChatUseCase useCase = newUseCase(model, rag(2, 0.6));

        StepVerifier.create(useCase.stream(command("q"))).expectNextCount(3).verifyComplete();

        verify(model).streamAnswer("q", List.of(), List.of(close));
    }

    @Test
    void withoutCandidatesTheModelIsStillCalledWithEmptyContext() {
        ChatModelPort model = mock(ChatModelPort.class);
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("no info"));

        StepVerifier.create(newUseCase(model).stream(command("¿Y esto?")))
                .expectNext(new TokenEvent("no info"), new DoneEvent(1))
                .verifyComplete();

        verify(model).streamAnswer("¿Y esto?", List.of(), List.of());
        verify(metrics).recordContext(eq(ContextOutcome.NO_CONTEXT), eq(0), any(Duration.class));
    }

    @Test
    void whenNoFragmentReachesTheThresholdTheContextIsEmpty() {
        ChatModelPort model = mock(ChatModelPort.class);
        when(knowledge.retrieve("q", 4)).thenReturn(Mono.just(List.of(fragment("Weak match.", 0.2))));
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("ok"));

        StepVerifier.create(newUseCase(model, rag(null, 0.6)).stream(command("q")))
                .expectNextCount(2)
                .verifyComplete();

        verify(model).streamAnswer("q", List.of(), List.of());
        verify(metrics).recordContext(eq(ContextOutcome.NO_CONTEXT), eq(0), any(Duration.class));
    }

    @Test
    void aRetrievalFailureIsTheContextUnavailableErrorAndTheModelIsNeverCalled() {
        ChatModelPort model = mock(ChatModelPort.class);
        when(knowledge.retrieve(any(), anyInt()))
                .thenReturn(Mono.error(new KnowledgeRetrievalException(new IllegalStateException("db down"))));

        StepVerifier.create(newUseCase(model).stream(command("q")))
                .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(KnowledgeRetrievalException.class)
                        .extracting(e -> ((KnowledgeRetrievalException) e).getResponseCode())
                        .isEqualTo(ResponseCodeEnum.CHAT_CONTEXT_UNAVAILABLE))
                .verify();

        verifyNoInteractions(model);
        verify(metrics).recordContext(eq(ContextOutcome.FAILED), eq(0), any(Duration.class));
        verify(metrics).recordResponse(eq(ChatOutcome.ERROR), any(Duration.class));
    }

    @Test
    void cancellingWhileTheContextIsBeingRetrievedRecordsNoContextFailure() {
        ChatModelPort model = mock(ChatModelPort.class);
        when(knowledge.retrieve(any(), anyInt())).thenReturn(Mono.never());

        StepVerifier.create(newUseCase(model).stream(command("q"))).thenCancel().verify();

        verify(metrics, never()).recordContext(any(), anyInt(), any(Duration.class));
        verifyNoInteractions(model);
    }

    @Test
    void contextLogsNeverCarryTheQuestionOrTheFragmentText(CapturedOutput output) {
        ChatModelPort model = mock(ChatModelPort.class);
        when(knowledge.retrieve(any(), anyInt()))
                .thenReturn(Mono.just(List.of(fragment("secret-policy-text", 0.9))));
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("ok"));

        StepVerifier.create(newUseCase(model).stream(new StreamChatCommand("secret-customer-question", "req-9")))
                .expectNextCount(3)
                .verifyComplete();

        assertThat(output.getOut()).contains("req-9").doesNotContain("secret-customer-question")
                .doesNotContain("secret-policy-text");
    }

    // --- sources of the answer (LAB-23) ---

    private static RagProperties withThreshold(double threshold) {
        return new RagProperties(null, threshold, null, NoContextMode.MODEL, null);
    }

    @Test
    void withContextTheSourcesComeJustBeforeTheFirstTokenNumberedFromOne() {
        ChatModelPort model = mock(ChatModelPort.class);
        when(knowledge.retrieve("¿Devoluciones?", 4)).thenReturn(Mono.just(List.of(
                fragment("Seven days to return.", 0.9), fragment("Refunds take ten days.", 0.8))));
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("Plazo [1]", " y reembolso [2]"));

        StepVerifier.create(newUseCase(model).stream(command("¿Devoluciones?")))
                .expectNext(new SourcesEvent(List.of(
                        new AnswerSource(1, "Title of returns.md", "Returns", "Seven days to return."),
                        new AnswerSource(2, "Title of returns.md", "Returns", "Refunds take ten days."))))
                .expectNext(new TokenEvent("Plazo [1]"), new TokenEvent(" y reembolso [2]"), new DoneEvent(2))
                .verifyComplete();
    }

    @Test
    void theNumbersFollowTheFragmentsHandedToTheModelNotTheCandidates() {
        ChatModelPort model = mock(ChatModelPort.class);
        when(knowledge.retrieve("q", 4)).thenReturn(Mono.just(List.of(
                fragment("First.", 0.9), fragment("Too far.", 0.2), fragment("Third.", 0.8))));
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("ok"));

        StepVerifier.create(newUseCase(model, withThreshold(0.6)).stream(command("q")))
                .assertNext(event -> assertThat(event).isInstanceOfSatisfying(SourcesEvent.class,
                        sources -> assertThat(sources.sources()).extracting(AnswerSource::number,
                                AnswerSource::text).containsExactly(
                                org.assertj.core.groups.Tuple.tuple(1, "First."),
                                org.assertj.core.groups.Tuple.tuple(2, "Third."))))
                .expectNextCount(2)
                .verifyComplete();
    }

    @Test
    void theSourcesCarryTheSameFragmentsTheModelReceives() {
        ChatModelPort model = mock(ChatModelPort.class);
        when(knowledge.retrieve("q", 4)).thenReturn(Mono.just(List.of(fragment("A.", 0.9), fragment("B.", 0.8))));
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("ok"));

        StepVerifier.create(newUseCase(model).stream(command("q"))).expectNextCount(3).verifyComplete();

        org.mockito.ArgumentCaptor<List<ContextFragment>> handed = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(model).streamAnswer(eq("q"), any(), handed.capture());
        assertThat(handed.getValue()).extracting(ContextFragment::text).containsExactly("A.", "B.");
    }

    @Test
    void withoutContextThereAreNoSourcesInEitherMode() {
        ChatModelPort model = (message, history, context) -> Flux.just("hola");

        StepVerifier.create(newUseCase(model).stream(command(QUESTION)))
                .expectNext(new TokenEvent("hola"), new DoneEvent(1))
                .verifyComplete();
        StepVerifier.create(newUseCase(model, fixedMessage("Sin información.")).stream(command(QUESTION)))
                .expectNext(new TokenEvent("Sin información."), new DoneEvent(1))
                .verifyComplete();
    }

    @Test
    void theSourcesAreNotTokensSoTheyDoNotChangeTheCountNorTheFirstTokenMetric() {
        ChatModelPort model = mock(ChatModelPort.class);
        when(knowledge.retrieve("q", 4)).thenReturn(Mono.just(List.of(fragment("A.", 0.9))));
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("a", "b"));

        StepVerifier.create(newUseCase(model).stream(command("q")))
                .expectNextCount(1)
                .expectNext(new TokenEvent("a"), new TokenEvent("b"), new DoneEvent(2))
                .verifyComplete();

        verify(metrics, times(1)).recordFirstToken(any(Duration.class));
    }

    @Test
    void aModelThatFailsBeforeItsFirstTokenStillEndsInAnErrorWithoutSources() {
        ChatModelPort model = mock(ChatModelPort.class);
        when(knowledge.retrieve("q", 4)).thenReturn(Mono.just(List.of(fragment("A.", 0.9))));
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.error(new ChatModelException(null)));

        StepVerifier.create(newUseCase(model).stream(command("q")))
                .expectError(ChatModelException.class)
                .verify();
    }

    @Test
    void aModelThatAnswersNothingSendsNoSources() {
        ChatModelPort model = mock(ChatModelPort.class);
        when(knowledge.retrieve("q", 4)).thenReturn(Mono.just(List.of(fragment("A.", 0.9))));
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.empty());

        StepVerifier.create(newUseCase(model).stream(command("q")))
                .expectNext(new DoneEvent(0))
                .verifyComplete();
    }

    @Test
    void aFailedRetrievalSendsNoSources() {
        ChatModelPort model = mock(ChatModelPort.class);
        when(knowledge.retrieve("q", 4)).thenReturn(Mono.error(new KnowledgeRetrievalException(null)));

        StepVerifier.create(newUseCase(model).stream(command("q")))
                .expectError(KnowledgeRetrievalException.class)
                .verify();
        verifyNoInteractions(model);
    }

    // --- quality of the citations (LAB-23) ---

    private StreamChatUseCase answeringWithContext(Flux<String> answer) {
        when(knowledge.retrieve(any(), anyInt())).thenReturn(Mono.just(List.of(
                fragment("Seven days.", 0.9), fragment("Ten days.", 0.8))));
        ChatModelPort model = (message, history, context) -> answer;
        return newUseCase(model);
    }

    @Test
    void anAnswerThatCitesOnlyItsSourcesIsRecordedAsValid() {
        StepVerifier.create(answeringWithContext(Flux.just("Siete días ", "[1] y diez ", "[2].")).stream(command("q")))
                .expectNextCount(5)
                .verifyComplete();

        verify(metrics).recordCitations(CitationOutcome.VALID);
        verify(metrics, times(1)).recordCitations(any());
    }

    @Test
    void aCitationOfASourceThatDoesNotExistIsRecordedAsInvalidAndLoggedWithoutText(CapturedOutput output) {
        StepVerifier.create(answeringWithContext(Flux.just("Dato secreto-del-bot [9].")).stream(
                        new StreamChatCommand("secret-customer-question", "req-31")))
                .expectNextCount(3)
                .verifyComplete();

        verify(metrics).recordCitations(CitationOutcome.INVALID);
        assertThat(output.getOut()).contains("req-31").contains("invalid=1")
                .doesNotContain("secret-customer-question").doesNotContain("secreto-del-bot")
                .doesNotContain("Seven days");
    }

    @Test
    void anAnswerWithContextThatCitesNothingIsRecordedAsNone() {
        StepVerifier.create(answeringWithContext(Flux.just("Sin citas.")).stream(command("q")))
                .expectNextCount(3)
                .verifyComplete();

        verify(metrics).recordCitations(CitationOutcome.NONE);
    }

    @Test
    void aMarkerSplitBetweenTokensCountsOnceItIsComplete() {
        StepVerifier.create(answeringWithContext(Flux.just("Dato [", "1", "].")).stream(command("q")))
                .expectNextCount(5)
                .verifyComplete();

        verify(metrics).recordCitations(CitationOutcome.VALID);
    }

    @Test
    void answersWithoutContextAreNotJudgedOnCitations() {
        StepVerifier.create(useCaseAnswering(Flux.just("Hola [1].")).stream(command(QUESTION)))
                .expectNextCount(2)
                .verifyComplete();
        StepVerifier.create(newUseCase(mock(ChatModelPort.class), fixedMessage("Sin información."))
                        .stream(command(QUESTION)))
                .expectNextCount(2)
                .verifyComplete();

        verify(metrics, never()).recordCitations(any());
    }

    @Test
    void anEmptyAnswerWithContextIsNotJudgedEither() {
        StepVerifier.create(answeringWithContext(Flux.empty()).stream(command("q")))
                .expectNext(new DoneEvent(0))
                .verifyComplete();

        verify(metrics, never()).recordCitations(any());
    }

    @Test
    void cancelledOrFailedAnswersAreNotJudged() {
        StepVerifier.create(answeringWithContext(Flux.concat(Flux.just("Dato [1]"),
                        Flux.error(new ChatModelException(null)))).stream(command("q")))
                .expectNextCount(3)
                .verifyComplete();
        Sinks.Many<String> source = Sinks.many().unicast().onBackpressureBuffer();
        StepVerifier.create(answeringWithContext(source.asFlux()).stream(command("q")))
                .then(() -> source.tryEmitNext("Dato [1]"))
                .expectNextCount(2)
                .thenCancel()
                .verify();

        verify(metrics, never()).recordCitations(any());
    }

    // --- fixed message without context ---

    private static RagProperties fixedMessage(String message) {
        return new RagProperties(null, null, null, NoContextMode.FIXED_MESSAGE, message);
    }

    @Test
    void withoutContextAndTheFixedMessageModeTheAnswerIsTheMessageAndTheModelIsNotCalled() {
        ChatModelPort model = mock(ChatModelPort.class);

        StepVerifier.create(newUseCase(model, fixedMessage("Sin información.")).stream(command("¿Y esto?")))
                .expectNext(new TokenEvent("Sin información."), new DoneEvent(1))
                .verifyComplete();

        verifyNoInteractions(model);
        verify(metrics).recordContext(eq(ContextOutcome.NO_CONTEXT), eq(0), any(Duration.class));
        verify(metrics, never()).recordFirstToken(any(Duration.class));
        verify(metrics).recordResponse(eq(ChatOutcome.COMPLETED), any(Duration.class));
    }

    @Test
    void theFixedMessageModeIsTheDefaultAndItsMessageHasADefault() {
        ChatModelPort model = mock(ChatModelPort.class);

        StepVerifier.create(newUseCase(model, new RagProperties(null, null, null, null, null))
                        .stream(command("¿Y esto?")))
                .expectNext(new TokenEvent(ChatConstants.DEFAULT_NO_CONTEXT_MESSAGE), new DoneEvent(1))
                .verifyComplete();

        verifyNoInteractions(model);
    }

    @Test
    void withContextTheModelAnswersEvenInFixedMessageMode() {
        ChatModelPort model = mock(ChatModelPort.class);
        List<ContextFragment> candidates = List.of(fragment("Seven days to return.", 0.9));
        when(knowledge.retrieve("q", 4)).thenReturn(Mono.just(candidates));
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("ok"));

        StepVerifier.create(newUseCase(model, fixedMessage("Sin información.")).stream(command("q")))
                .expectNextCount(1)
                .expectNext(new TokenEvent("ok"), new DoneEvent(1))
                .verifyComplete();

        verify(model).streamAnswer("q", List.of(), candidates);
        verify(metrics).recordFirstToken(any(Duration.class));
    }

    @Test
    void whenTheThresholdLeavesNothingTheFixedMessageIsTheAnswer() {
        ChatModelPort model = mock(ChatModelPort.class);
        when(knowledge.retrieve("q", 4)).thenReturn(Mono.just(List.of(fragment("Weak match.", 0.2))));
        RagProperties properties = new RagProperties(null, 0.6, null, NoContextMode.FIXED_MESSAGE,
                "Sin información.");

        StepVerifier.create(newUseCase(model, properties).stream(command("q")))
                .expectNext(new TokenEvent("Sin información."), new DoneEvent(1))
                .verifyComplete();

        verifyNoInteractions(model);
    }

    @Test
    void aRetrievalFailureIsStillAnErrorAndNeverTheFixedMessage() {
        ChatModelPort model = mock(ChatModelPort.class);
        when(knowledge.retrieve(any(), anyInt()))
                .thenReturn(Mono.error(new KnowledgeRetrievalException(new IllegalStateException("db down"))));

        StepVerifier.create(newUseCase(model, fixedMessage("Sin información.")).stream(command("q")))
                .expectError(KnowledgeRetrievalException.class)
                .verify();
    }

    // --- review fixes ---

    @Test
    void aSearchThatCompletesWithoutAValueIsTreatedAsNoContext() {
        ChatModelPort model = mock(ChatModelPort.class);
        when(knowledge.retrieve(any(), anyInt())).thenReturn(Mono.empty());
        when(model.streamAnswer(any(), any(), any())).thenReturn(Flux.just("ok"));

        StepVerifier.create(newUseCase(model).stream(command("q")))
                .expectNext(new TokenEvent("ok"), new DoneEvent(1))
                .verifyComplete();

        verify(model).streamAnswer("q", List.of(), List.of());
        verify(metrics).recordContext(eq(ContextOutcome.NO_CONTEXT), eq(0), any(Duration.class));
    }

    @Test
    void aFailureOfTheSelectorIsNotCountedAsAFailedRetrieval() {
        ChatModelPort model = mock(ChatModelPort.class);
        ContextSelector selector = mock(ContextSelector.class);
        when(knowledge.retrieve(any(), anyInt())).thenReturn(Mono.just(List.of(fragment("Text.", 0.9))));
        when(selector.select(any(RetrievedContext.class), anyDouble(), anyInt()))
                .thenThrow(new IllegalStateException("bug"));
        StreamChatUseCase useCase = new StreamChatUseCase(model, knowledge, selector,
                history(new MemoryProperties(null, null, null)), metrics,
                new ChatProperties(MAX_LENGTH), rag(null, null), new NoOpChatTrace(), smallTalk());

        StepVerifier.create(useCase.stream(command("q"))).expectError(IllegalStateException.class).verify();

        verify(metrics, never()).recordContext(eq(ContextOutcome.FAILED), anyInt(), any(Duration.class));
        verify(metrics).recordResponse(eq(ChatOutcome.ERROR), any(Duration.class));
        verifyNoInteractions(model);
    }

    @Test
    void aRetrievalFailureIsLoggedOnceWithItsRequestId(CapturedOutput output) {
        ChatModelPort model = mock(ChatModelPort.class);
        when(knowledge.retrieve(any(), anyInt()))
                .thenReturn(Mono.error(new KnowledgeRetrievalException(new IllegalStateException("db down"))));

        StepVerifier.create(newUseCase(model).stream(new StreamChatCommand("q", "req-55")))
                .expectError(KnowledgeRetrievalException.class)
                .verify();

        assertThat(output.getOut().split("Chat answer failed", -1)).hasSize(2);
        assertThat(output.getOut()).contains("req-55").doesNotContain("Context retrieval failed");
    }

    @Test
    void emitsThePersistedTurnIdInDoneAndStoresDeliveredDocumentIdsAndTraceIdWhenAConversationIsPresent() {
        String conversationId = "3f1b6c52-8d0e-4c1a-9a53-7b2a0c9d4e11";
        String expectedTurnId = "2b6f1a04-9c44-4d30-9f51-8f2a10c4c7a9";
        when(memory.recent(any(), anyInt())).thenReturn(Mono.just(List.of()));
        when(memory.saveTurn(any(), any())).thenReturn(Mono.just(expectedTurnId));
        when(knowledge.retrieve(any(), anyInt())).thenReturn(Mono.just(List.of(
                new ContextFragment("returns/returns-01-return-policy.md", "Title 1", "Sec 1", 0, "A.", 0.9),
                new ContextFragment("returns-01-return-policy.md", "Title 1", "Sec 2", 1, "B.", 0.85),
                new ContextFragment("returns-05-faq-returns.pdf", "Title 2", "Sec 1", 0, "C.", 0.8))));
        ChatModelPort model = (message, history, context) -> Flux.just("Respuesta");

        StepVerifier.create(newUseCase(model).stream(
                        new StreamChatCommand("¿Devoluciones?", "req-101", conversationId)))
                .expectNextCount(1)
                .expectNext(new TokenEvent("Respuesta"))
                .expectNext(new DoneEvent(1, expectedTurnId))
                .verifyComplete();

        verify(memory).saveTurn(
                new com.shoplab.chat.domain.model.ConversationId(conversationId),
                new com.shoplab.chat.domain.model.ConversationTurn(
                        "¿Devoluciones?",
                        "Respuesta",
                        List.of("returns-01-return-policy", "returns-05-faq-returns"),
                        com.shoplab.chat.domain.model.ConversationTurn.traceIdOf("req-101")));
    }
}

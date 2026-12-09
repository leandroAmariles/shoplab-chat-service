package com.shoplab.chat.infrastructure.out.rerank;

import com.shoplab.chat.application.port.out.RerankerPort;
import com.shoplab.chat.domain.model.ContextFragment;
import com.shoplab.chat.domain.model.RerankedCandidate;
import java.util.List;
import java.util.stream.IntStream;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

/**
 * Asks {@code rerank-service} to score the candidates over HTTP (specs/LAB-38, {@code POST /rerank}). One attempt: the
 * wait is bounded by whoever subscribes, and every failure is the error of the {@code Mono}. The candidates travel
 * numbered {@code "0"}, {@code "1"}, ..., so the answer points back at them whatever their source and position are.
 * Nothing of the request or the answer is logged.
 */
public class HttpRerankerClient implements RerankerPort {

    private static final String RERANK_PATH = "/rerank";

    private final WebClient client;

    public HttpRerankerClient(WebClient client) {
        this.client = client;
    }

    @Override
    public Mono<List<RerankedCandidate>> rerank(String question, List<ContextFragment> candidates, int topN) {
        List<Candidate> sent = IntStream.range(0, candidates.size())
                .mapToObj(index -> new Candidate(Integer.toString(index), candidates.get(index).text()))
                .toList();
        return client.post()
                .uri(RERANK_PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new RerankRequest(question, sent, topN))
                .retrieve()
                .bodyToMono(RerankResponse.class)
                .switchIfEmpty(Mono.error(() -> new IllegalStateException("The reranker answered without a body")))
                .map(HttpRerankerClient::toRanking);
    }

    /** An id that is not a number is not one of ours: the {@code NumberFormatException} makes the answer invalid. */
    private static List<RerankedCandidate> toRanking(RerankResponse response) {
        if (response.results() == null) {
            throw new IllegalArgumentException("The reranker answered without results");
        }
        return response.results().stream()
                .map(scored -> new RerankedCandidate(Integer.parseInt(scored.id()), scored.score()))
                .toList();
    }

    private record RerankRequest(String query, List<Candidate> candidates, int topN) {
    }

    private record Candidate(String id, String text) {
    }

    private record RerankResponse(String model, List<Scored> results) {
    }

    private record Scored(String id, double score, int rank) {
    }
}

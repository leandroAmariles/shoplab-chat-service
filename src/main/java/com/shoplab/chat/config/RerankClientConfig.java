package com.shoplab.chat.config;

import com.shoplab.chat.application.port.out.RerankerPort;
import com.shoplab.chat.infrastructure.out.rerank.HttpRerankerClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

/** The client of {@code rerank-service}, over a {@code WebClient} that forwards the request id and trace (LAB-38). */
@Configuration
@EnableConfigurationProperties(RerankProperties.class)
public class RerankClientConfig {

    @Bean
    public RerankerPort rerankerPort(WebClient.Builder builder, RerankProperties properties) {
        WebClient client = builder.clone()
                .baseUrl(properties.baseUrl())
                .filter(RetrievalClientConfig.propagateRequest())
                .build();
        return new HttpRerankerClient(client);
    }
}

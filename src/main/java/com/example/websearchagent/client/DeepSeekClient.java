package com.example.websearchagent.client;

import com.example.websearchagent.config.AgentProperties;
import com.example.websearchagent.error.AgentException;
import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@Component
public class DeepSeekClient {

    private static final Logger log = LoggerFactory.getLogger(DeepSeekClient.class);

    private final WebClient webClient;

    public DeepSeekClient(WebClient.Builder builder, AgentProperties properties) {
        this.webClient = builder
                .baseUrl(properties.getDeepseek().getBaseUrl())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.getDeepseek().getApiKey())
                .build();
    }

    public Mono<JsonNode> complete(JsonNode request) {
        log.info("[DeepSeek][non-stream][request] {}", request);
        return webClient.post()
                .uri("/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .retrieve()
                .onStatus(HttpStatus::isError, response -> response.bodyToMono(String.class)
                        .defaultIfEmpty("DeepSeek request failed")
                        .map(body -> new AgentException(response.statusCode(), "DeepSeek error: " + body)))
                .bodyToMono(JsonNode.class)
                .doOnNext(response -> log.info("[DeepSeek][non-stream][response] {}", response))
                .doOnError(error -> log.error("[DeepSeek][non-stream][error] {}", error.getMessage()));
    }

    public Flux<String> stream(JsonNode request) {
        log.info("[DeepSeek][stream][request] {}", request);
        return webClient.post()
                .uri("/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .bodyValue(request)
                .retrieve()
                .onStatus(HttpStatus::isError, response -> response.bodyToMono(String.class)
                        .defaultIfEmpty("DeepSeek request failed")
                        .map(body -> new AgentException(response.statusCode(), "DeepSeek error: " + body)))
                .bodyToFlux(String.class)
                .doOnNext(response -> log.info("[DeepSeek][stream][response] {}", response))
                .doOnError(error -> log.error("[DeepSeek][stream][error] {}", error.getMessage()));
    }
}

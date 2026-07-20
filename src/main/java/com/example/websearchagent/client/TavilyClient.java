package com.example.websearchagent.client;

import com.example.websearchagent.config.AgentProperties;
import com.example.websearchagent.error.AgentException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

@Component
public class TavilyClient {

    private static final Logger log = LoggerFactory.getLogger(TavilyClient.class);

    private final WebClient webClient;
    private final ObjectMapper objectMapper;

    public TavilyClient(WebClient.Builder builder, AgentProperties properties, ObjectMapper objectMapper) {
        this.webClient = builder
                .baseUrl(properties.getTavily().getBaseUrl())
                .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + properties.getTavily().getApiKey())
                .build();
        this.objectMapper = objectMapper;
    }

    public Mono<JsonNode> search(String query, int maxResults) {
        ObjectNode request = objectMapper.createObjectNode();
        request.put("query", query);
        request.put("search_depth", "advanced");
        request.put("max_results", Math.max(1, Math.min(maxResults, 10)));
        request.put("include_answer", true);
        request.put("include_raw_content", false);

        log.info("[Tavily][request] {}", request);
        return webClient.post()
                .uri("/search")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .bodyValue(request)
                .retrieve()
                .onStatus(HttpStatus::isError, response -> response.bodyToMono(String.class)
                        .defaultIfEmpty("Tavily request failed")
                        .map(body -> new AgentException(response.statusCode(), "Tavily error: " + body)))
                .bodyToMono(JsonNode.class)
                .doOnNext(response -> log.info("[Tavily][response] {}", response))
                .doOnError(error -> log.error("[Tavily][error] {}", error.getMessage()))
                .map(this::compactResult);
    }

    private JsonNode compactResult(JsonNode source) {
        ObjectNode compact = objectMapper.createObjectNode();
        if (source.hasNonNull("answer")) {
            compact.set("answer", source.get("answer"));
        }
        ArrayNode results = compact.putArray("results");
        JsonNode sourceResults = source.path("results");
        if (sourceResults.isArray()) {
            for (JsonNode item : sourceResults) {
                ObjectNode result = results.addObject();
                copy(item, result, "title");
                copy(item, result, "url");
                copy(item, result, "content");
                copy(item, result, "score");
                copy(item, result, "published_date");
            }
        }
        return compact;
    }

    private void copy(JsonNode source, ObjectNode target, String field) {
        if (source.hasNonNull(field)) {
            target.set(field, source.get(field));
        }
    }
}

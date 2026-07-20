package com.example.websearchagent.service;

import com.example.websearchagent.client.TavilyClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

@Service
public class TavilyTool {

    private final TavilyClient tavilyClient;
    private final ObjectMapper objectMapper;

    public TavilyTool(TavilyClient tavilyClient, ObjectMapper objectMapper) {
        this.tavilyClient = tavilyClient;
        this.objectMapper = objectMapper;
    }

    public Mono<ObjectNode> execute(JsonNode toolCall) {
        String toolCallId = toolCall.path("id").asText();
        String functionName = toolCall.path("function").path("name").asText();
        if (!"tavily_search".equals(functionName)) {
            return Mono.just(toolMessage(toolCallId, "{\"error\":\"Unsupported tool\"}"));
        }

        try {
            JsonNode arguments = objectMapper.readTree(
                    toolCall.path("function").path("arguments").asText("{}"));
            String query = arguments.path("query").asText();
            if (query.trim().isEmpty()) {
                return Mono.just(toolMessage(toolCallId, "{\"error\":\"query is required\"}"));
            }
            int maxResults = arguments.path("max_results").asInt(5);
            return tavilyClient.search(query, maxResults)
                    .map(result -> toolMessage(toolCallId, result.toString()))
                    .onErrorResume(error -> Mono.just(toolMessage(toolCallId,
                            errorJson(error.getMessage()).toString())));
        } catch (Exception exception) {
            return Mono.just(toolMessage(toolCallId, errorJson("Invalid tool arguments").toString()));
        }
    }

    private ObjectNode toolMessage(String toolCallId, String content) {
        ObjectNode message = objectMapper.createObjectNode();
        message.put("role", "tool");
        message.put("tool_call_id", toolCallId);
        message.put("content", content);
        return message;
    }

    private ObjectNode errorJson(String message) {
        ObjectNode error = objectMapper.createObjectNode();
        error.put("error", message == null ? "Tool execution failed" : message);
        return error;
    }
}

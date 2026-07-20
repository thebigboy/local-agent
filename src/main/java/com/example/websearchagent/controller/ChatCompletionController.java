package com.example.websearchagent.controller;

import com.example.websearchagent.service.WebSearchAgentService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Collections;
import java.util.Map;

@RestController
@RequestMapping("/v1")
public class ChatCompletionController {

    private final WebSearchAgentService agentService;

    public ChatCompletionController(WebSearchAgentService agentService) {
        this.agentService = agentService;
    }

    @PostMapping(value = "/chat/completions", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<?>> chatCompletions(@RequestBody ObjectNode request) {
        if (request.path("stream").asBoolean(false)) {
            Flux<ServerSentEvent<String>> body = agentService.stream(request);
            return Mono.just(ResponseEntity.ok()
                    .contentType(MediaType.TEXT_EVENT_STREAM)
                    .body(body));
        }
        return agentService.complete(request)
                .map(body -> ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(body));
    }

    @GetMapping("/models")
    public Map<String, Object> models() {
        Map<String, Object> model = new java.util.LinkedHashMap<String, Object>();
        model.put("id", "deepseek-chat");
        model.put("object", "model");
        model.put("owned_by", "deepseek");
        Map<String, Object> response = new java.util.LinkedHashMap<String, Object>();
        response.put("object", "list");
        response.put("data", Collections.singletonList(model));
        return response;
    }

    @GetMapping("/health")
    public Map<String, String> health() {
        return Collections.singletonMap("status", "ok");
    }
}

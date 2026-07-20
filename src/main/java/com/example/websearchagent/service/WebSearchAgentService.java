package com.example.websearchagent.service;

import com.example.websearchagent.client.DeepSeekClient;
import com.example.websearchagent.config.AgentProperties;
import com.example.websearchagent.error.AgentException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.Disposable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

@Service
public class WebSearchAgentService {

    private static final String RESEARCH_PROMPT =
            "You are a web-enabled assistant. Use tavily_search when the question depends on current, " +
            "recent, changing, niche, or externally verifiable information. You may search multiple times. " +
            "Do not search for casual conversation, writing, translation, or stable knowledge you already know. " +
            "When using search results, preserve useful source URLs for the final answer.";

    private static final String FINAL_PROMPT =
            "Now provide the final answer to the user's original request. Use the research above when relevant. " +
            "Be accurate and concise, include source links for claims based on web search, and do not mention " +
            "the internal tool-calling or research process.";

    private final DeepSeekClient deepSeekClient;
    private final TavilyTool tavilyTool;
    private final AgentProperties properties;
    private final ObjectMapper objectMapper;

    public WebSearchAgentService(DeepSeekClient deepSeekClient,
                                 TavilyTool tavilyTool,
                                 AgentProperties properties,
                                 ObjectMapper objectMapper) {
        this.deepSeekClient = deepSeekClient;
        this.tavilyTool = tavilyTool;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public Mono<JsonNode> complete(ObjectNode clientRequest) {
        validate(clientRequest);
        properties.validate();
        boolean webSearchEnabled = isWebSearchEnabled(clientRequest);
        return conversationContext(clientRequest, webSearchEnabled, event -> { })
                .flatMap(messages -> deepSeekClient.complete(
                        finalRequest(clientRequest, messages, false, webSearchEnabled)));
    }

    public Flux<ServerSentEvent<String>> stream(ObjectNode clientRequest) {
        validate(clientRequest);
        properties.validate();
        boolean webSearchEnabled = isWebSearchEnabled(clientRequest);
        boolean includeProcess = clientRequest.path("include_agent_process").asBoolean(false);

        return Flux.create(sink -> {
            Consumer<ObjectNode> processListener = event -> {
                if (includeProcess && !sink.isCancelled()) {
                    sink.next(ServerSentEvent.builder(event.toString())
                            .event("agent_process")
                            .build());
                }
            };

            Disposable subscription = conversationContext(clientRequest, webSearchEnabled, processListener)
                    .flatMapMany(messages -> {
                        processListener.accept(processEvent("answer_started")
                                .put("message", "正在生成最终回答"));
                        return deepSeekClient.stream(
                                finalRequest(clientRequest, messages, true, webSearchEnabled));
                    })
                    .filter(data -> data != null && !data.trim().isEmpty())
                    .map(data -> ServerSentEvent.builder(data).build())
                    .subscribe(
                            sink::next,
                            error -> {
                                sink.next(errorEvent(error));
                                sink.next(ServerSentEvent.builder("[DONE]").build());
                                sink.complete();
                            },
                            sink::complete);
            sink.onCancel(subscription::dispose);
        });
    }

    private Mono<ArrayNode> conversationContext(ObjectNode clientRequest,
                                                boolean webSearchEnabled,
                                                Consumer<ObjectNode> processListener) {
        if (!webSearchEnabled) {
            return Mono.just(clientRequest.withArray("messages").deepCopy());
        }
        return research(clientRequest, processListener);
    }

    private Mono<ArrayNode> research(ObjectNode clientRequest, Consumer<ObjectNode> processListener) {
        processListener.accept(processEvent("research_started")
                .put("message", "正在判断是否需要联网检索"));
        ArrayNode messages = clientRequest.withArray("messages").deepCopy();
        ObjectNode system = objectMapper.createObjectNode();
        system.put("role", "system");
        system.put("content", RESEARCH_PROMPT);
        messages.insert(0, system);
        return researchRound(clientRequest, messages, 0, processListener);
    }

    private Mono<ArrayNode> researchRound(ObjectNode clientRequest,
                                          ArrayNode messages,
                                          int round,
                                          Consumer<ObjectNode> processListener) {
        if (round >= properties.getMaxToolRounds()) {
            processListener.accept(processEvent("research_completed")
                    .put("message", "已达到最大检索轮数")
                    .put("rounds", round));
            return Mono.just(messages);
        }

        processListener.accept(processEvent("research_round_started")
                .put("round", round + 1)
                .put("message", "模型正在规划检索"));

        ObjectNode request = clientRequest.deepCopy();
        request.put("stream", false);
        request.set("messages", messages);
        request.set("tools", toolDefinitions());
        request.put("tool_choice", "auto");
        request.remove("stream_options");
        removeInternalFields(request);
        ensureModel(request);

        return deepSeekClient.complete(request).flatMap(response -> {
            JsonNode message = response.path("choices").path(0).path("message");
            if (message.isMissingNode() || !message.isObject()) {
                return Mono.error(new AgentException(HttpStatus.BAD_GATEWAY,
                        "DeepSeek returned no assistant message"));
            }

            messages.add(message.deepCopy());
            JsonNode toolCalls = message.path("tool_calls");
            if (!toolCalls.isArray() || toolCalls.size() == 0) {
                processListener.accept(processEvent("research_completed")
                        .put("message", round == 0 ? "本轮无需调用联网工具" : "联网检索完成")
                        .put("rounds", round + 1));
                return Mono.just(messages);
            }

            List<JsonNode> calls = new ArrayList<JsonNode>();
            toolCalls.forEach(calls::add);
            return Flux.fromIterable(calls)
                    .concatMap(call -> {
                        processListener.accept(toolStartedEvent(call, round + 1));
                        return tavilyTool.execute(call)
                                .doOnNext(result -> processListener.accept(
                                        toolCompletedEvent(call, result, round + 1)));
                    })
                    .doOnNext(messages::add)
                    .then(Mono.defer(() -> researchRound(
                            clientRequest, messages, round + 1, processListener)));
        });
    }

    private ObjectNode finalRequest(ObjectNode clientRequest,
                                    ArrayNode researchedMessages,
                                    boolean stream,
                                    boolean webSearchEnabled) {
        ObjectNode request = clientRequest.deepCopy();
        ArrayNode messages = researchedMessages.deepCopy();
        if (webSearchEnabled) {
            ObjectNode finalInstruction = objectMapper.createObjectNode();
            finalInstruction.put("role", "user");
            finalInstruction.put("content", FINAL_PROMPT);
            messages.add(finalInstruction);
        }

        request.set("messages", messages);
        request.put("stream", stream);
        request.remove("tools");
        request.remove("tool_choice");
        removeInternalFields(request);
        if (!stream) {
            request.remove("stream_options");
        }
        ensureModel(request);
        return request;
    }

    private ArrayNode toolDefinitions() {
        ArrayNode tools = objectMapper.createArrayNode();
        ObjectNode function = tools.addObject();
        function.put("type", "function");
        ObjectNode definition = function.putObject("function");
        definition.put("name", "tavily_search");
        definition.put("description", "Search the public web for current and factual information.");
        ObjectNode parameters = definition.putObject("parameters");
        parameters.put("type", "object");
        ObjectNode propertiesNode = parameters.putObject("properties");
        propertiesNode.putObject("query")
                .put("type", "string")
                .put("description", "A focused web search query");
        propertiesNode.putObject("max_results")
                .put("type", "integer")
                .put("minimum", 1)
                .put("maximum", 10)
                .put("description", "Number of results, normally 5");
        parameters.putArray("required").add("query");
        return tools;
    }

    private void validate(ObjectNode request) {
        JsonNode messages = request.get("messages");
        if (messages == null || !messages.isArray() || messages.size() == 0) {
            throw new IllegalArgumentException("messages must be a non-empty array");
        }
    }

    private void ensureModel(ObjectNode request) {
        if (!request.hasNonNull("model") || request.path("model").asText().trim().isEmpty()) {
            request.put("model", properties.getDefaultModel());
        }
    }

    private boolean isWebSearchEnabled(ObjectNode request) {
        return !request.has("web_search") || request.path("web_search").asBoolean(true);
    }

    private void removeInternalFields(ObjectNode request) {
        request.remove("web_search");
        request.remove("include_agent_process");
    }

    private ObjectNode processEvent(String type) {
        ObjectNode event = objectMapper.createObjectNode();
        event.put("type", type);
        return event;
    }

    private ObjectNode toolStartedEvent(JsonNode toolCall, int round) {
        ObjectNode event = processEvent("tool_started");
        event.put("round", round);
        event.put("call_id", toolCall.path("id").asText());
        event.put("tool", toolCall.path("function").path("name").asText());
        event.set("input", parseJson(toolCall.path("function").path("arguments").asText("{}")));
        return event;
    }

    private ObjectNode toolCompletedEvent(JsonNode toolCall, ObjectNode toolResult, int round) {
        ObjectNode event = processEvent("tool_completed");
        event.put("round", round);
        event.put("call_id", toolCall.path("id").asText());
        event.put("tool", toolCall.path("function").path("name").asText());
        event.set("output", parseJson(toolResult.path("content").asText("{}")));
        return event;
    }

    private JsonNode parseJson(String value) {
        try {
            return objectMapper.readTree(value);
        } catch (Exception exception) {
            return objectMapper.getNodeFactory().textNode(value);
        }
    }

    private ServerSentEvent<String> errorEvent(Throwable error) {
        ObjectNode root = objectMapper.createObjectNode();
        ObjectNode detail = root.putObject("error");
        detail.put("message", error.getMessage());
        detail.put("type", "agent_error");
        return ServerSentEvent.builder(root.toString()).event("error").build();
    }
}

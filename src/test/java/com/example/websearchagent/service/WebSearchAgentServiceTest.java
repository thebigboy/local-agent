package com.example.websearchagent.service;

import com.example.websearchagent.client.DeepSeekClient;
import com.example.websearchagent.config.AgentProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WebSearchAgentServiceTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private DeepSeekClient deepSeekClient;
    private TavilyTool tavilyTool;
    private WebSearchAgentService service;

    @BeforeEach
    void setUp() {
        deepSeekClient = mock(DeepSeekClient.class);
        tavilyTool = mock(TavilyTool.class);
        AgentProperties properties = new AgentProperties();
        properties.getDeepseek().setApiKey("test-deepseek-key");
        properties.getTavily().setApiKey("test-tavily-key");
        service = new WebSearchAgentService(deepSeekClient, tavilyTool, properties, objectMapper);
    }

    @Test
    void completesWithoutSearchWhenModelDoesNotRequestTool() throws Exception {
        JsonNode researchResponse = objectMapper.readTree(
                "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"draft\"}}]}");
        JsonNode finalResponse = objectMapper.readTree(
                "{\"id\":\"chat-1\",\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"hello\"}}]}");
        when(deepSeekClient.complete(any())).thenReturn(Mono.just(researchResponse), Mono.just(finalResponse));

        JsonNode result = service.complete(request("hello")).block();

        assertThat(result.path("id").asText()).isEqualTo("chat-1");
        verify(tavilyTool, never()).execute(any());
        verify(deepSeekClient, times(2)).complete(any());
    }

    @Test
    void executesRequestedSearchAndIncludesToolResultInFinalRequest() throws Exception {
        JsonNode toolResponse = objectMapper.readTree(
                "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null," +
                "\"tool_calls\":[{\"id\":\"call-1\",\"type\":\"function\",\"function\":{" +
                "\"name\":\"tavily_search\",\"arguments\":\"{\\\"query\\\":\\\"latest Java news\\\"}\"}}]}}]}");
        JsonNode researchDone = objectMapper.readTree(
                "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"researched draft\"}}]}");
        JsonNode finalResponse = objectMapper.readTree(
                "{\"id\":\"chat-2\",\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"answer\"}}]}");
        ObjectNode toolMessage = objectMapper.createObjectNode();
        toolMessage.put("role", "tool");
        toolMessage.put("tool_call_id", "call-1");
        toolMessage.put("content", "{\"results\":[{\"url\":\"https://example.com\"}]}");
        when(tavilyTool.execute(any())).thenReturn(Mono.just(toolMessage));
        when(deepSeekClient.complete(any()))
                .thenReturn(Mono.just(toolResponse), Mono.just(researchDone), Mono.just(finalResponse));

        service.complete(request("What is new in Java?")).block();

        ArgumentCaptor<JsonNode> captor = ArgumentCaptor.forClass(JsonNode.class);
        verify(deepSeekClient, times(3)).complete(captor.capture());
        JsonNode finalRequest = captor.getAllValues().get(2);
        assertThat(finalRequest.has("tools")).isFalse();
        assertThat(finalRequest.has("web_search")).isFalse();
        assertThat(finalRequest.path("stream").asBoolean()).isFalse();
        assertThat(finalRequest.path("messages").toString()).contains("https://example.com");
        verify(tavilyTool).execute(any());
    }

    @Test
    void bypassesResearchAndToolsWhenWebSearchIsDisabled() throws Exception {
        JsonNode finalResponse = objectMapper.readTree(
                "{\"id\":\"chat-offline\",\"choices\":[{\"message\":{" +
                "\"role\":\"assistant\",\"content\":\"offline answer\"}}]}");
        when(deepSeekClient.complete(any())).thenReturn(Mono.just(finalResponse));
        ObjectNode request = request("Explain Java streams");
        request.put("web_search", false);

        service.complete(request).block();

        ArgumentCaptor<JsonNode> captor = ArgumentCaptor.forClass(JsonNode.class);
        verify(deepSeekClient).complete(captor.capture());
        JsonNode outboundRequest = captor.getValue();
        assertThat(outboundRequest.has("web_search")).isFalse();
        assertThat(outboundRequest.has("tools")).isFalse();
        assertThat(outboundRequest.path("messages").size()).isEqualTo(1);
        verify(tavilyTool, never()).execute(any());
    }

    @Test
    void streamsToolInputAndOutputAsOptInProcessEvents() throws Exception {
        JsonNode toolResponse = objectMapper.readTree(
                "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":null," +
                "\"tool_calls\":[{\"id\":\"call-process\",\"type\":\"function\",\"function\":{" +
                "\"name\":\"tavily_search\",\"arguments\":\"{\\\"query\\\":\\\"Spring news\\\"}\"}}]}}]}");
        JsonNode researchDone = objectMapper.readTree(
                "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"ready\"}}]}");
        ObjectNode toolMessage = objectMapper.createObjectNode();
        toolMessage.put("role", "tool");
        toolMessage.put("tool_call_id", "call-process");
        toolMessage.put("content", "{\"results\":[{\"title\":\"Spring News\",\"url\":\"https://spring.io\"}]}");
        when(tavilyTool.execute(any())).thenReturn(Mono.just(toolMessage));
        when(deepSeekClient.complete(any())).thenReturn(Mono.just(toolResponse), Mono.just(researchDone));
        when(deepSeekClient.stream(any())).thenReturn(Flux.just(
                "{\"choices\":[{\"delta\":{\"content\":\"answer\"}}]}", "[DONE]"));
        ObjectNode request = request("latest Spring news");
        request.put("stream", true);
        request.put("include_agent_process", true);

        List<ServerSentEvent<String>> events = service.stream(request).collectList().block();

        assertThat(events).isNotNull();
        assertThat(events).extracting(ServerSentEvent::event)
                .contains("agent_process");
        assertThat(events).extracting(ServerSentEvent::data)
                .anyMatch(data -> data.contains("\"type\":\"tool_started\"") && data.contains("Spring news"))
                .anyMatch(data -> data.contains("\"type\":\"tool_completed\"") && data.contains("spring.io"))
                .anyMatch(data -> data.contains("\"type\":\"answer_started\""));

        ArgumentCaptor<JsonNode> captor = ArgumentCaptor.forClass(JsonNode.class);
        verify(deepSeekClient).stream(captor.capture());
        assertThat(captor.getValue().has("include_agent_process")).isFalse();
    }

    private ObjectNode request(String content) {
        ObjectNode request = objectMapper.createObjectNode();
        request.put("model", "deepseek-chat");
        request.put("stream", false);
        request.putArray("messages").addObject()
                .put("role", "user")
                .put("content", content);
        return request;
    }
}

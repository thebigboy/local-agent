package com.example.websearchagent.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "agent")
public class AgentProperties {

    private final Provider deepseek = new Provider();
    private final Provider tavily = new Provider();
    private int maxToolRounds = 4;
    private String defaultModel = "deepseek-chat";

    public Provider getDeepseek() {
        return deepseek;
    }

    public Provider getTavily() {
        return tavily;
    }

    public int getMaxToolRounds() {
        return maxToolRounds;
    }

    public void setMaxToolRounds(int maxToolRounds) {
        this.maxToolRounds = maxToolRounds;
    }

    public String getDefaultModel() {
        return defaultModel;
    }

    public void setDefaultModel(String defaultModel) {
        this.defaultModel = defaultModel;
    }

    public void validate() {
        if (isBlank(deepseek.apiKey)) {
            throw new IllegalStateException("DEEPSEEK_API_KEY is not configured");
        }
        if (isBlank(tavily.apiKey)) {
            throw new IllegalStateException("TAVILY_API_KEY is not configured");
        }
    }

    private boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    public static class Provider {
        private String baseUrl;
        private String apiKey;

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }
    }
}

package dev.wuxin.agent.llm;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * @param timeout limit for one HTTP attempt
 * @param maxTokens output limit for one request, including reasoning
 * @param thinking let the model reason before it answers, at the cost of time and tokens
 */
@ConfigurationProperties("wuxin.llm.deepseek")
public record DeepSeekProperties(
        String apiKey,
        @DefaultValue("https://api.deepseek.com") String baseUrl,
        @DefaultValue("deepseek-flash") String model,
        @DefaultValue("60s") Duration timeout,
        @DefaultValue("4096") int maxTokens,
        @DefaultValue("false") boolean thinking) {
    public DeepSeekProperties {
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("A DeepSeek API key is required");
        }
        if (!timeout.isPositive() || maxTokens < 1) {
            throw new IllegalArgumentException("The DeepSeek timeout and token limit must be positive");
        }
    }

    /** Keeps the API key out of logs. */
    @Override
    public String toString() {
        return "DeepSeekProperties[baseUrl=%s, model=%s, timeout=%s, maxTokens=%d, thinking=%s]"
                .formatted(baseUrl, model, timeout, maxTokens, thinking);
    }
}

package dev.wuxin.agent.llm;

/** Tokens billed for one successful request. Completion tokens include any reasoning. */
public record TokenUsage(int promptTokens, int completionTokens) {
    public int totalTokens() {
        return promptTokens + completionTokens;
    }
}

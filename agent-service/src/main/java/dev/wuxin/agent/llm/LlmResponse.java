package dev.wuxin.agent.llm;

import org.springframework.ai.chat.messages.AssistantMessage;

import java.util.List;

/**
 * A complete answer with text, tool calls or both. Treat both as untrusted.
 *
 * @param message append this unchanged to the conversation before any tool results,
 *                because it carries reasoning that some models require back
 * @param toolCalls parsed calls to tools offered in the request
 * @param model the model reported by the provider, which can differ from the requested name
 */
public record LlmResponse(AssistantMessage message, List<ToolCall> toolCalls, TokenUsage usage, String model) {
    public LlmResponse {
        toolCalls = List.copyOf(toolCalls);
    }

    /** Empty when the model only requested tools. */
    public String text() {
        return message.getText() == null ? "" : message.getText();
    }
}

package dev.wuxin.agent.llm;

import dev.wuxin.agent.exception.InvalidLlmResponseException;
import dev.wuxin.agent.exception.LlmUnavailableException;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.List;

/**
 * One request to a model. The provider never runs a tool. The caller decides whether to run
 * a requested tool, then calls again with the response message and the tool result appended.
 */
public interface LlmProvider {
    /**
     * @throws LlmUnavailableException if the provider refused the request or could not be reached
     * @throws InvalidLlmResponseException if the answer is incomplete or malformed
     */
    LlmResponse chat(List<Message> messages, List<ToolDefinition> tools);
}

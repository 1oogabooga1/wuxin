package dev.wuxin.agent.llm;

import dev.wuxin.agent.exception.InvalidLlmResponseException;
import dev.wuxin.agent.exception.LlmUnavailableException;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.FinishReasonCategory;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.deepseek.DeepSeekChatModel;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.deepseek.api.DeepSeekApi;
import org.springframework.ai.deepseek.api.DeepSeekApi.FunctionTool;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

/** Calls DeepSeek through Spring AI. Thread-safe and shared between requests. */
public final class DeepSeekProvider implements LlmProvider {
    // The Spring AI default retries ten times with waits of up to three minutes.
    private static final RetryPolicy SERVER_ERRORS = RetryPolicy.builder()
            .includes(TransientAiException.class)
            .maxRetries(2)
            .delay(Duration.ofMillis(500))
            .multiplier(2)
            .build();

    private final DeepSeekChatModel model;
    private final DeepSeekChatOptions options;

    public DeepSeekProvider(DeepSeekProperties properties) {
        var http = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(properties.timeout()).build());
        http.setReadTimeout(properties.timeout());
        var api = DeepSeekApi.builder()
                .baseUrl(properties.baseUrl())
                .apiKey(properties.apiKey())
                .restClientBuilder(RestClient.builder().requestFactory(http))
                .build();
        var defaults = DeepSeekChatOptions.builder().model(properties.model()).maxTokens(properties.maxTokens());
        // DeepSeek enables thinking when the field is absent, so always send a choice.
        this.options = (properties.thinking() ? defaults.enableThinking() : defaults.disableThinking()).build();
        this.model = DeepSeekChatModel.builder()
                .deepSeekApi(api)
                .options(options)
                .retryTemplate(new RetryTemplate(SERVER_ERRORS))
                .build();
    }

    @Override
    public LlmResponse chat(List<Message> messages, List<ToolDefinition> tools) {
        if (messages.isEmpty()) {
            throw new IllegalArgumentException("At least one message is required");
        }
        // Send definitions only. Spring AI receives no callback that it could execute.
        var functions = tools.stream()
                .map(tool -> new FunctionTool(
                        new FunctionTool.Function(tool.description(), tool.name(), tool.inputSchema())))
                .toList();
        var request = functions.isEmpty() ? options : options.mutate().tools(functions).build();
        var offered = tools.stream().map(ToolDefinition::name).collect(Collectors.toSet());

        ChatResponse response;
        try {
            response = model.call(new Prompt(messages, request));
        } catch (TransientAiException | NonTransientAiException | ResourceAccessException e) {
            throw new LlmUnavailableException(e);
        } catch (RuntimeException e) {
            // Includes finish reasons unknown to Spring AI, such as insufficient_system_resource.
            throw new InvalidLlmResponseException("unreadable completion", e);
        }
        var result = response.getResult();
        if (result == null) {
            throw new InvalidLlmResponseException("no completion");
        }
        // A truncated answer can still look valid, so accept only a normal finish.
        var finish = result.getMetadata().getFinishReasonCategory();
        if (finish != FinishReasonCategory.COMPLETED && finish != FinishReasonCategory.TOOL_CALL) {
            throw new InvalidLlmResponseException("generation ended with " + finish);
        }
        var usage = response.getMetadata().getUsage();
        if (usage instanceof EmptyUsage) {
            throw new InvalidLlmResponseException("no token usage");
        }
        var answer = new LlmResponse(result.getOutput(),
                ToolCallParser.parse(result.getOutput().getToolCalls(), offered),
                new TokenUsage(usage.getPromptTokens(), usage.getCompletionTokens()),
                response.getMetadata().getModel());
        if (answer.toolCalls().isEmpty() && answer.text().isBlank()) {
            throw new InvalidLlmResponseException("neither text nor tool calls");
        }
        return answer;
    }
}

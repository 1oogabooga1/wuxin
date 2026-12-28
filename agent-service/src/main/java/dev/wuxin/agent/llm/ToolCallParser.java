package dev.wuxin.agent.llm;

import dev.wuxin.agent.exception.InvalidLlmResponseException;
import org.springframework.ai.chat.messages.AssistantMessage;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Converts raw tool calls from any provider. One bad call rejects the whole response. */
final class ToolCallParser {
    private static final TypeReference<Map<String, Object>> ARGUMENTS = new TypeReference<>() { };
    private static final JsonMapper JSON = JsonMapper.builder(
                    JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build())
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private ToolCallParser() { }

    static List<ToolCall> parse(List<AssistantMessage.ToolCall> calls, Set<String> offeredTools) {
        var ids = new HashSet<String>();
        var parsed = new ArrayList<ToolCall>();
        for (var call : calls) {
            if (call.id() == null || call.id().isBlank() || !ids.add(call.id())) {
                throw new InvalidLlmResponseException("missing or repeated tool call ID");
            }
            if (call.name() == null || !offeredTools.contains(call.name())) {
                throw new InvalidLlmResponseException("tool was not offered");
            }
            parsed.add(new ToolCall(call.id(), call.name(), arguments(call.arguments())));
        }
        return parsed;
    }

    private static Map<String, Object> arguments(String json) {
        // Models can send an empty string for a tool without parameters.
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        Map<String, Object> arguments;
        try {
            arguments = JSON.readValue(json, ARGUMENTS);
        } catch (JacksonException e) {
            throw new InvalidLlmResponseException("tool arguments are not a JSON object", e);
        }
        if (arguments == null) {
            throw new InvalidLlmResponseException("tool arguments are not a JSON object");
        }
        return Collections.unmodifiableMap(arguments);
    }
}

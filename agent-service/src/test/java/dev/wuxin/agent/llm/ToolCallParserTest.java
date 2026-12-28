package dev.wuxin.agent.llm;

import dev.wuxin.agent.exception.InvalidLlmResponseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.AssistantMessage;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ToolCallParserTest {
    @Test
    void keepsTheOrderOfCallsAndAcceptsMissingArguments() {
        assertEquals(List.of(new ToolCall("1", "run", Map.of("input", List.of(2, 1))),
                        new ToolCall("2", "read", Map.of()), new ToolCall("3", "read", Map.of())),
                parse(call("1", "run", "{\"input\":[2,1]}"), call("2", "read", ""), call("3", "read", "{}")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "42", "{\"input\":[1", "{} {}", "{\"input\":[1],\"input\":[2]}"})
    void rejectsArgumentsThatAreNotOneUnambiguousObject(String arguments) {
        assertThrows(InvalidLlmResponseException.class, () -> parse(call("1", "run", arguments)));
    }

    @Test
    void rejectsUnknownToolsAndUnusableIds() {
        assertThrows(InvalidLlmResponseException.class, () -> parse(call("1", "submit", "{}")));
        assertThrows(InvalidLlmResponseException.class, () -> parse(call("", "run", "{}")));
        assertThrows(InvalidLlmResponseException.class,
                () -> parse(call("1", "run", "{}"), call("1", "read", "{}")));
    }

    private static List<ToolCall> parse(AssistantMessage.ToolCall... calls) {
        return ToolCallParser.parse(List.of(calls), Set.of("run", "read"));
    }

    private static AssistantMessage.ToolCall call(String id, String name, String arguments) {
        return new AssistantMessage.ToolCall(id, "function", name, arguments);
    }
}

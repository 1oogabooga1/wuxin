package dev.wuxin.agent.llm;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Opt-in and billed. Sends only the synthetic text below to the real DeepSeek API. */
@EnabledIfEnvironmentVariable(named = "WUXIN_TEST_DEEPSEEK_API_KEY", matches = ".+")
class DeepSeekLiveTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void completesAToolConversation(boolean thinking) {
        var provider = new DeepSeekProvider(new DeepSeekProperties(System.getenv("WUXIN_TEST_DEEPSEEK_API_KEY"),
                "https://api.deepseek.com", "deepseek-flash", Duration.ofSeconds(60), 4096, thinking));
        var tools = List.of(ToolDefinition.builder().name("get_current_task")
                .description("Read the active exercise.")
                .inputSchema("{\"type\":\"object\",\"properties\":{}}").build());
        Message question = new UserMessage("Call get_current_task, then repeat its topic in one short sentence.");

        var first = provider.chat(List.of(question), tools);
        assertEquals(1, first.toolCalls().size());
        assertTrue(first.usage().totalTokens() > 0);

        var call = first.toolCalls().getFirst();
        var result = ToolResponseMessage.builder().responses(List.of(new ToolResponseMessage.ToolResponse(
                call.id(), call.name(), "{\"topic\":\"C arrays\"}"))).build();
        assertFalse(provider.chat(List.of(question, first.message(), result), tools).text().isBlank());
    }
}

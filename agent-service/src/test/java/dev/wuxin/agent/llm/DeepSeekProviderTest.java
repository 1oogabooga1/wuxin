package dev.wuxin.agent.llm;

import com.sun.net.httpserver.HttpServer;
import dev.wuxin.agent.exception.InvalidLlmResponseException;
import dev.wuxin.agent.exception.LlmUnavailableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.tool.definition.ToolDefinition;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the real HTTP client against a scripted local server. No key or network is needed. */
class DeepSeekProviderTest {
    private static final JsonMapper JSON = JsonMapper.shared();
    private static final List<Message> QUESTION = List.of(new UserMessage("Find a failing input."));
    private static final ToolDefinition RUN = ToolDefinition.builder().name("run_candidate")
            .description("Run the program on one input.")
            .inputSchema("""
                    {"type":"object","properties":{"input":{"type":"array","items":{"type":"integer"}}}}
                    """).build();

    private record Reply(int status, String body) { }

    private final Queue<Reply> replies = new ArrayDeque<>();
    private final List<JsonNode> requests = Collections.synchronizedList(new ArrayList<>());
    private final List<String> authorizations = Collections.synchronizedList(new ArrayList<>());
    private final CountDownLatch finished = new CountDownLatch(1);
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private HttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(executor);
        server.createContext("/chat/completions", exchange -> {
            requests.add(JSON.readTree(exchange.getRequestBody().readAllBytes()));
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            Reply reply;
            synchronized (replies) {
                reply = replies.poll();
            }
            if (reply == null) {
                // No scripted reply means that the server hangs until the test ends.
                try {
                    finished.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                exchange.close();
                return;
            }
            byte[] body = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        finished.countDown();
        server.stop(0);
        executor.close();
    }

    @Test
    void sendsTheConfiguredRequestAndReadsTheAnswer() {
        reply(200, completion("stop", "{\"role\":\"assistant\",\"content\":\"[-2, -2]\"}"));

        var response = provider(false).chat(
                List.of(new SystemMessage("You help beginners."), QUESTION.getFirst()), List.of());

        assertEquals("[-2, -2]", response.text());
        assertTrue(response.toolCalls().isEmpty());
        assertEquals(new TokenUsage(12, 5), response.usage());
        assertEquals(17, response.usage().totalTokens());
        assertEquals("served-model", response.model());
        var request = requests.getFirst();
        assertEquals("Bearer test-key", authorizations.getFirst());
        assertEquals("test-model", request.get("model").asString());
        assertEquals(256, request.get("max_tokens").asInt());
        assertEquals("disabled", request.at("/thinking/type").asString());
        assertEquals("system", request.at("/messages/0/role").asString());
        assertEquals("Find a failing input.", request.at("/messages/1/content").asString());
        assertFalse(request.has("tools"));
    }

    @Test
    void returnsToolCallsWithoutRunningThemAndReplaysTheConversation() {
        reply(200, completion("tool_calls", """
                {"role":"assistant","content":null,"reasoning_content":"Negative numbers look risky.",
                 "tool_calls":[{"id":"call-1","type":"function",
                   "function":{"name":"run_candidate","arguments":"{\\"input\\":[-2,-2]}"}}]}
                """));
        reply(200, completion("stop", "{\"role\":\"assistant\",\"content\":\"Trace [-2, -2].\"}"));
        var provider = provider(true);

        var first = provider.chat(QUESTION, List.of(RUN));

        assertEquals(List.of(new ToolCall("call-1", "run_candidate", Map.of("input", List.of(-2, -2)))),
                first.toolCalls());
        assertEquals("", first.text());
        assertEquals(1, requests.size());
        assertEquals("enabled", requests.getFirst().at("/thinking/type").asString());
        assertEquals("run_candidate", requests.getFirst().at("/tools/0/function/name").asString());
        assertEquals("integer", requests.getFirst()
                .at("/tools/0/function/parameters/properties/input/items/type").asString());

        var toolResult = ToolResponseMessage.builder().responses(List.of(
                new ToolResponseMessage.ToolResponse("call-1", "run_candidate", "{\"value\":0}"))).build();
        var second = provider.chat(List.of(QUESTION.getFirst(), first.message(), toolResult), List.of(RUN));

        assertEquals("Trace [-2, -2].", second.text());
        var replayed = requests.get(1).get("messages");
        assertEquals("Negative numbers look risky.", replayed.at("/1/reasoning_content").asString());
        assertEquals("call-1", replayed.at("/1/tool_calls/0/id").asString());
        assertEquals("{\"input\":[-2,-2]}", replayed.at("/1/tool_calls/0/function/arguments").asString());
        assertEquals("tool", replayed.at("/2/role").asString());
        assertEquals("call-1", replayed.at("/2/tool_call_id").asString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"length", "content_filter", "insufficient_system_resource", "aborted"})
    void rejectsAnswersThatDidNotFinishNormally(String finishReason) {
        reply(200, completion(finishReason, "{\"role\":\"assistant\",\"content\":\"[-2]\"}"));
        assertThrows(InvalidLlmResponseException.class, () -> provider(false).chat(QUESTION, List.of()));
        assertEquals(1, requests.size());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "not json",
            "{}",
            "{\"choices\":[]}",
            "{\"choices\":[{\"index\":0,\"finish_reason\":\"stop\"}]}",
            "{\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"content\":\"no usage\"}}]}"})
    void rejectsMalformedCompletions(String body) {
        reply(200, body);
        assertThrows(InvalidLlmResponseException.class, () -> provider(false).chat(QUESTION, List.of()));
    }

    @Test
    void rejectsAnEmptyAnswerAndAToolThatWasNotOffered() {
        reply(200, completion("stop", "{\"role\":\"assistant\",\"content\":\" \"}"));
        assertThrows(InvalidLlmResponseException.class, () -> provider(false).chat(QUESTION, List.of()));
        reply(200, completion("tool_calls", """
                {"role":"assistant","tool_calls":[{"id":"1","type":"function",
                  "function":{"name":"read_hidden_tests","arguments":"{}"}}]}
                """));
        assertThrows(InvalidLlmResponseException.class, () -> provider(false).chat(QUESTION, List.of(RUN)));
    }

    @Test
    void retriesAServerErrorOnce() {
        reply(503, "overloaded");
        reply(200, completion("stop", "{\"role\":\"assistant\",\"content\":\"ok\"}"));
        assertEquals("ok", provider(false).chat(QUESTION, List.of()).text());
        assertEquals(2, requests.size());
    }

    @ParameterizedTest
    @CsvSource({"500, 3", "400, 1", "401, 1", "402, 1", "429, 1"})
    void reportsHttpErrorsAfterABoundedNumberOfAttempts(int status, int attempts) {
        for (int i = 0; i < attempts; i++) {
            reply(status, "private provider details");
        }
        var failure = assertThrows(LlmUnavailableException.class, () -> provider(false).chat(QUESTION, List.of()));
        assertNotNull(failure.getCause());
        assertFalse(failure.getMessage().contains("private"));
        assertEquals(attempts, requests.size());
    }

    @Test
    void aSilentServerTimesOutWithoutARetry() {
        var provider = new DeepSeekProvider(properties(Duration.ofMillis(300), false));
        assertThrows(LlmUnavailableException.class, () -> provider.chat(QUESTION, List.of()));
        assertEquals(1, requests.size());
    }

    @Test
    void requiresAMessage() {
        assertThrows(IllegalArgumentException.class, () -> provider(false).chat(List.of(), List.of()));
        assertTrue(requests.isEmpty());
    }

    private DeepSeekProvider provider(boolean thinking) {
        return new DeepSeekProvider(properties(Duration.ofSeconds(10), thinking));
    }

    private DeepSeekProperties properties(Duration timeout, boolean thinking) {
        String url = "http://" + server.getAddress().getAddress().getHostAddress() + ":" + server.getAddress().getPort();
        return new DeepSeekProperties("test-key", url, "test-model", timeout, 256, thinking);
    }

    private void reply(int status, String body) {
        synchronized (replies) {
            replies.add(new Reply(status, body));
        }
    }

    private static String completion(String finishReason, String message) {
        return """
                {"id":"1","object":"chat.completion","created":1,"model":"served-model",
                 "choices":[{"index":0,"finish_reason":"%s","message":%s}],
                 "usage":{"prompt_tokens":12,"completion_tokens":5,"total_tokens":17}}
                """.formatted(finishReason, message);
    }
}

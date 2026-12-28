# Wuxin 五芯 · Agent service

This module reads course context through [MCP](../mcp-server/README.md#agent-integration) and talks to language models. The tutor flow, prompts, model routing and hint policy are planned.

## Call a model

Depend on [LlmProvider](src/main/java/dev/wuxin/agent/llm/LlmProvider.java). Messages and tool definitions use Spring AI types.

```java
LlmResponse response = llmProvider.chat(messages, tools);
```

| Result | Meaning |
|---|---|
| `text()` | The answer, or an empty string if the model only requested tools. |
| `toolCalls()` | Calls to offered tools, with arguments parsed from JSON. |
| `message()` | The original answer. Append it unchanged before any tool results. |
| `usage()` | Prompt and completion tokens for this request. |
| `model()` | The model reported by the provider. |

The provider never runs a tool. The caller checks the arguments, decides whether to run the tool, then calls `chat` again with `message()` and a `ToolResponseMessage` appended. DeepSeek rejects a tool conversation in thinking mode if the reasoning in `message()` is missing.

`LlmUnavailableException` means that the provider refused the request or could not be reached. `InvalidLlmResponseException` means that the answer was truncated, filtered, malformed or requested a tool that was not offered. Stop on either one. Treat text and arguments as untrusted.

## Configure DeepSeek

Import `LlmConfiguration`. It creates the provider only if an API key is set. Keep the key outside the repository.

| Property | Environment variable | Default |
|---|---|---|
| `wuxin.llm.deepseek.api-key` | `WUXIN_LLM_DEEPSEEK_APIKEY` | None |
| `wuxin.llm.deepseek.base-url` | `WUXIN_LLM_DEEPSEEK_BASEURL` | `https://api.deepseek.com` |
| `wuxin.llm.deepseek.model` | `WUXIN_LLM_DEEPSEEK_MODEL` | `deepseek-flash` |
| `wuxin.llm.deepseek.timeout` | `WUXIN_LLM_DEEPSEEK_TIMEOUT` | `60s` per attempt |
| `wuxin.llm.deepseek.max-tokens` | `WUXIN_LLM_DEEPSEEK_MAXTOKENS` | `4096`, including reasoning |
| `wuxin.llm.deepseek.thinking` | `WUXIN_LLM_DEEPSEEK_THINKING` | `false` |

Server errors are retried twice. Timeouts, rate limits and other client errors are not retried. Failed attempts are not included in `usage()`.

Every message leaves the machine for an external service. Send synthetic data only.

## Testing

`./mvnw clean verify` uses a scripted local server and needs no key. To check the real API, set `WUXIN_TEST_DEEPSEEK_API_KEY` and run the opt-in test. It makes four small billed requests.

```sh
./mvnw -pl agent-service -am test -Dtest=DeepSeekLiveTest -Dsurefire.failIfNoSpecifiedTests=false
```

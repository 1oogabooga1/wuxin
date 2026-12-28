package dev.wuxin.agent.exception;

/** The model provider refused the request or could not be reached. */
public final class LlmUnavailableException extends RuntimeException {
    public LlmUnavailableException(Throwable cause) {
        super("Model provider unavailable", cause);
    }
}

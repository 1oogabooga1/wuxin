package dev.wuxin.agent.exception;

/** The model answered, but the answer is incomplete or outside the agreed contract. */
public final class InvalidLlmResponseException extends RuntimeException {
    public InvalidLlmResponseException(String reason) {
        super("Invalid model response: " + reason);
    }

    public InvalidLlmResponseException(String reason, Throwable cause) {
        super("Invalid model response: " + reason, cause);
    }
}

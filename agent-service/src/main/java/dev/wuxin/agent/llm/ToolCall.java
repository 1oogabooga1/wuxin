package dev.wuxin.agent.llm;

import java.util.Map;

/** A request from the model to run an offered tool. The arguments are not checked against its schema. */
public record ToolCall(String id, String name, Map<String, Object> arguments) { }

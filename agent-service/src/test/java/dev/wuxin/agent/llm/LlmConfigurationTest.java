package dev.wuxin.agent.llm;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LlmConfigurationTest {
    @Test
    void startsWithoutAKeyButOffersNoProvider() {
        try (var context = start(Map.of())) {
            assertTrue(context.getBeansOfType(LlmProvider.class).isEmpty());
        }
    }

    @Test
    void aKeyIsEnoughToConfigureDeepSeekAndIsNeverPrinted() {
        try (var context = start(Map.of("wuxin.llm.deepseek.api-key", "secret-key"))) {
            assertEquals(1, context.getBeansOfType(LlmProvider.class).size());
            var properties = context.getBean(DeepSeekProperties.class);
            assertEquals(new DeepSeekProperties("secret-key", "https://api.deepseek.com", "deepseek-flash",
                    Duration.ofSeconds(60), 4096, false), properties);
            assertFalse(properties.toString().contains("secret-key"));
        }
    }

    @Test
    void rejectsUnusableSettings() {
        assertThrows(BeanCreationException.class, () -> start(Map.of("wuxin.llm.deepseek.api-key", " ")));
        assertThrows(BeanCreationException.class, () -> start(
                Map.of("wuxin.llm.deepseek.api-key", "secret-key", "wuxin.llm.deepseek.max-tokens", "0")));
    }

    private static AnnotationConfigApplicationContext start(Map<String, Object> settings) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", settings));
        context.register(LlmConfiguration.class);
        context.refresh();
        return context;
    }
}

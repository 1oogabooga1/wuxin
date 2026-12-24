package dev.wuxin.agent.llm;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class LlmConfiguration {
    /** Without a key there is no provider, so other parts of the agent can start and be tested. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty("wuxin.llm.deepseek.api-key")
    @EnableConfigurationProperties(DeepSeekProperties.class)
    static class DeepSeek {
        @Bean
        DeepSeekProvider deepSeekProvider(DeepSeekProperties properties) {
            return new DeepSeekProvider(properties);
        }
    }
}

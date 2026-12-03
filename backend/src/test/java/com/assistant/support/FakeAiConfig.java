package com.assistant.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * TEST ONLY. Replaces both Bedrock clients with offline fakes: {@link FakeEmbeddingClient}
 * for Titan and {@link FakeLlmClient} for Claude. Nothing in the tests calls AWS.
 */
@TestConfiguration(proxyBeanMethods = false)
public class FakeAiConfig {

    @Bean
    @Primary
    public FakeEmbeddingClient fakeEmbeddingClient() {
        return new FakeEmbeddingClient();
    }

    @Bean
    @Primary
    public FakeLlmClient fakeLlmClient() {
        return new FakeLlmClient();
    }
}

package com.assistant.support;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** TEST ONLY. Replaces the Bedrock embedding client with {@link FakeEmbeddingClient}. */
@TestConfiguration(proxyBeanMethods = false)
public class FakeEmbeddingConfig {

    @Bean
    @Primary
    public FakeEmbeddingClient fakeEmbeddingClient() {
        return new FakeEmbeddingClient();
    }
}

package com.assistant;

import com.assistant.support.FakeEmbeddingConfig;
import org.springframework.boot.SpringApplication;

/**
 * DEV/TEST ONLY: runs the real application with the offline {@code FakeEmbeddingClient}
 * instead of Bedrock, e.g. to work on the UI without AWS credentials:
 *
 * <pre>./mvnw spring-boot:test-run</pre>
 *
 * Lives in the test sources, so it is never part of the packaged application.
 */
public class TestAssistantApplication {

    public static void main(String[] args) {
        SpringApplication.from(AssistantApplication::main).with(FakeEmbeddingConfig.class).run(args);
    }
}

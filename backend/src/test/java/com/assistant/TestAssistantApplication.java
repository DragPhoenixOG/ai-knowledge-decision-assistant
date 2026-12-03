package com.assistant;

import com.assistant.support.FakeAiConfig;
import org.springframework.boot.SpringApplication;

/**
 * DEV/TEST ONLY: runs the real application with the offline fakes
 * ({@code FakeEmbeddingClient}, {@code FakeLlmClient}) instead of Bedrock, e.g. to work on
 * the UI without AWS credentials. Answers are canned, not real LLM output:
 *
 * <pre>./mvnw spring-boot:test-run</pre>
 *
 * Lives in the test sources, so it is never part of the packaged application.
 */
public class TestAssistantApplication {

    public static void main(String[] args) {
        SpringApplication.from(AssistantApplication::main).with(FakeAiConfig.class).run(args);
    }
}

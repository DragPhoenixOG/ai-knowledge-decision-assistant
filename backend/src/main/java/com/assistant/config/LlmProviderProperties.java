package com.assistant.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Which API the two LLM calls go to, bound from {@code app.llm.*}.
 *
 * @param provider {@code bedrock} (default): Claude through the AWS SDK's InvokeModel, signed with
 *                 the IAM keys. {@code bedrock-openai}: any model on Bedrock's OpenAI-compatible
 *                 Chat Completions endpoint, authenticated with a Bedrock API key.
 * @param baseUrl  the OpenAI-compatible endpoint, e.g. {@code https://bedrock-mantle.us-east-1.api.aws/v1}
 * @param apiKey   the Bedrock API key ({@code AWS_BEARER_TOKEN_BEDROCK}); never logged
 */
@ConfigurationProperties(prefix = "app.llm")
public record LlmProviderProperties(String provider, String baseUrl, String apiKey) {

    public static final String BEDROCK = "bedrock";
    public static final String BEDROCK_OPENAI = "bedrock-openai";

    @Override
    public String toString() {
        return "LlmProviderProperties[provider=" + provider + ", baseUrl=" + baseUrl + ", apiKey=***]";
    }
}

package com.assistant.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsSessionCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.awscore.retry.AwsRetryStrategy;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClientBuilder;

/**
 * The single Bedrock Runtime client shared by embeddings and the LLM.
 *
 * <p>Credentials use the standard AWS variable names. When {@code AWS_ACCESS_KEY_ID} and
 * {@code AWS_SECRET_ACCESS_KEY} are set (as environment variables, or in {@code .env},
 * which the AWS SDK itself would not read) they are used directly. Otherwise the SDK's
 * default chain resolves credentials lazily on the first call (environment, ~/.aws
 * profile, SSO, instance role), so the app still starts without AWS configured.
 */
@Configuration
public class BedrockConfig {

    @Bean(destroyMethod = "close")
    BedrockRuntimeClient bedrockRuntimeClient(AppProperties props) {
        return configure(BedrockRuntimeClient.builder(), props).build();
    }

    /**
     * Region, credentials, time limits and retry policy. Public so tests can build the same
     * client against a local stub endpoint and exercise the real retry behaviour.
     */
    public static BedrockRuntimeClientBuilder configure(BedrockRuntimeClientBuilder builder, AppProperties props) {
        AppProperties.Bedrock bedrock = props.bedrock();
        return builder
            .region(Region.of(props.aws().region()))
            .credentialsProvider(credentialsProvider(props.aws()))
            .overrideConfiguration(o -> o
                .apiCallAttemptTimeout(bedrock.attemptTimeout())
                .apiCallTimeout(bedrock.callTimeout())
                // Transient failures (throttling, attempt timeouts, 5xx, connection errors)
                // are retried once, after an exponential backoff with jitter. Anything else
                // (access denied, validation, unknown model) fails at once: retrying can't
                // fix it. The caller then turns the failure into a clear error
                // (LLM_UNAVAILABLE for a question, FAILED with a reason for a document).
                .retryStrategy(AwsRetryStrategy.standardRetryStrategy().toBuilder()
                    .maxAttempts(2)
                    .build()));
    }

    static AwsCredentialsProvider credentialsProvider(AppProperties.Aws aws) {
        if (StringUtils.hasText(aws.accessKeyId()) && StringUtils.hasText(aws.secretAccessKey())) {
            return StaticCredentialsProvider.create(StringUtils.hasText(aws.sessionToken())
                ? AwsSessionCredentials.create(aws.accessKeyId(), aws.secretAccessKey(), aws.sessionToken())
                : AwsBasicCredentials.create(aws.accessKeyId(), aws.secretAccessKey()));
        }
        return DefaultCredentialsProvider.builder().build();
    }
}

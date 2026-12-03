package com.assistant.config;

import java.time.Duration;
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
        return BedrockRuntimeClient.builder()
            .region(Region.of(props.aws().region()))
            .credentialsProvider(credentialsProvider(props.aws()))
            .overrideConfiguration(o -> o
                // An answer-generation call can take tens of seconds on a large context.
                .apiCallAttemptTimeout(Duration.ofSeconds(60))
                .apiCallTimeout(Duration.ofSeconds(130))
                // Throttling, timeouts and transient 5xx are retried once, after an
                // exponential backoff with jitter; anything else fails at once. The caller
                // then turns the failure into a clear error (LLM_UNAVAILABLE / FAILED doc).
                .retryStrategy(AwsRetryStrategy.standardRetryStrategy().toBuilder()
                    .maxAttempts(2)
                    .build()))
            .build();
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

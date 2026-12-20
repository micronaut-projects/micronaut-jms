package io.micronaut.jms.sqs.configuration;

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import jakarta.inject.Singleton;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;

import java.net.URI;

/**
 * An SQS client of the runtime classpath whose region falls back, when {@code aws.region} is absent, to a property
 * outside the prefixes whose change releases the SQS connection factory retained with it.
 */
@Factory
@Requires(property = FallbackPropertySqsClientFactory.ENABLED)
class FallbackPropertySqsClientFactory {

    static final String ENABLED = "test.fallback-sqs.enabled";
    static final String REGION = "test.fallback-sqs.region";

    @Singleton
    @Replaces(SqsClient.class)
    @Bean(preDestroy = "close")
    SqsClient sqsClient(@Value("${aws.region:" + REGION + ":us-east-1}") String region) {
        return SqsClient.builder()
            .endpointOverride(URI.create("http://localhost:4566"))
            .region(Region.of(region))
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
            .build();
    }
}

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
 * An SQS client of the runtime classpath built with an endpoint read through {@code @Value}, outside the prefixes
 * whose change releases the SQS connection factory retained with it.
 */
@Factory
@Requires(property = RawPropertySqsClientFactory.ENDPOINT)
class RawPropertySqsClientFactory {

    static final String ENDPOINT = "test.raw-sqs.endpoint";

    @Singleton
    @Replaces(SqsClient.class)
    @Bean(preDestroy = "close")
    SqsClient sqsClient(@Value("${" + ENDPOINT + "}") String endpoint) {
        return SqsClient.builder()
            .endpointOverride(URI.create(endpoint))
            .region(Region.US_EAST_1)
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
            .build();
    }
}

package io.micronaut.jms.dev;

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.SqsClientBuilder;

import java.net.URI;

/**
 * An SQS client of the runtime classpath, outside the reloadable classes of the application, that copies its
 * settings rather than reading the environment: one the SQS connection factory can be retained with. It reads them
 * through a configuration bean, whose prefix the context observes, so that a change of the endpoint releases it, and
 * builds it from a builder bean, as micronaut-aws does, which a {@code BeanCreatedEventListener} of the application
 * may customize.
 */
@Factory
@Requires(property = RuntimeSqsClientFactory.ENDPOINT)
class RuntimeSqsClientFactory {

    static final String ENDPOINT = RuntimeSqsSettings.PREFIX + ".endpoint";

    @Singleton
    @Replaces(SqsClientBuilder.class)
    SqsClientBuilder sqsClientBuilder(RuntimeSqsSettings settings) {
        return SqsClient.builder()
            .endpointOverride(URI.create(settings.getEndpoint()))
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(settings.getAccessKey(), settings.getSecretKey())))
            .region(Region.of(settings.getRegion()));
    }

    @Singleton
    @Replaces(SqsClient.class)
    @Bean(preDestroy = "close")
    SqsClient sqsClient(SqsClientBuilder builder) {
        return builder.build();
    }
}

package io.micronaut.jms.sqs.configuration;

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Replaces;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;

import java.net.URI;

/**
 * An SQS client of the runtime classpath built from a configuration bean that also reads a property outside its
 * prefix through {@code @Value}, whose change the context does not observe.
 */
@Factory
@Requires(property = RawPropertySettingsSqsClientFactory.Settings.PREFIX + ".region")
class RawPropertySettingsSqsClientFactory {

    @Singleton
    @Replaces(SqsClient.class)
    @Bean(preDestroy = "close")
    SqsClient sqsClient(Settings settings) {
        return SqsClient.builder()
            .endpointOverride(URI.create(settings.endpoint))
            .region(Region.of(settings.getRegion()))
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
            .build();
    }

    /**
     * The region under its prefix, and the endpoint outside it.
     */
    @ConfigurationProperties(Settings.PREFIX)
    static class Settings {

        static final String PREFIX = "test.raw-settings";

        String endpoint;

        @Inject
        void readEndpoint(@Value("${test.unrelated.endpoint}") String endpoint) {
            this.endpoint = endpoint;
        }

        private String region;

        public String getRegion() {
            return region;
        }

        public void setRegion(String region) {
            this.region = region;
        }
    }
}

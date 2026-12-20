package io.micronaut.jms.dev;

import io.micronaut.context.annotation.ConfigurationProperties;

/**
 * What the SQS client of {@link RuntimeSqsClientFactory} is built with.
 */
@ConfigurationProperties(RuntimeSqsSettings.PREFIX)
public class RuntimeSqsSettings {

    static final String PREFIX = "dev-reload.sqs";

    private String endpoint;
    private String region;
    private String accessKey;
    private String secretKey;

    public String getEndpoint() {
        return endpoint;
    }

    public void setEndpoint(String endpoint) {
        this.endpoint = endpoint;
    }

    public String getRegion() {
        return region;
    }

    public void setRegion(String region) {
        this.region = region;
    }

    public String getAccessKey() {
        return accessKey;
    }

    public void setAccessKey(String accessKey) {
        this.accessKey = accessKey;
    }

    public String getSecretKey() {
        return secretKey;
    }

    public void setSecretKey(String secretKey) {
        this.secretKey = secretKey;
    }
}

package io.micronaut.jms.sqs.configuration;

import io.micronaut.context.annotation.ConfigurationProperties;

/**
 * What the SQS client of the tests is made with, read through a configuration bean.
 */
@ConfigurationProperties("test.sqs")
public class TestSqsSettings {

    private String client;

    /**
     * @return The kind of client to make
     */
    public String getClient() {
        return client;
    }

    /**
     * @param client The kind of client to make
     */
    public void setClient(String client) {
        this.client = client;
    }
}

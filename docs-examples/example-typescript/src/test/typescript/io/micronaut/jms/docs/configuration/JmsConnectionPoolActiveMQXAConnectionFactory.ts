import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { EachBean, Factory, Primary } from "java:io.micronaut.context.annotation";
import { JMSConfigurationProperties } from "java:io.micronaut.jms.configuration.properties";
import { JMSConnectionPool } from "java:io.micronaut.jms.pool";
import { Singleton } from "java:jakarta.inject";
import { ActiveMQXAConnectionFactory } from "java:org.apache.activemq";
// end::imports[]

@Requires({ property: "spec.name", value: "CustomBrokerSpec" })
// tag::clazz[]
@Factory
export class JmsConnectionPoolActiveMQXAConnectionFactory {

    constructor(private readonly properties: JMSConfigurationProperties) {
    }

    @EachBean(ActiveMQXAConnectionFactory)
    @Singleton
    @Primary
    createJmsConnectionPool(connectionFactory: ActiveMQXAConnectionFactory): JMSConnectionPool {
        return new JMSConnectionPool(
            connectionFactory, this.properties.getInitialPoolSize(), this.properties.getMaxPoolSize());
    }
}
// end::clazz[]

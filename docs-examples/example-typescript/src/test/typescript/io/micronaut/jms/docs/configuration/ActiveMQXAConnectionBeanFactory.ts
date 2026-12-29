import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { Factory } from "java:io.micronaut.context.annotation";
import { ActiveMqClassicConfigurationProperties } from "java:io.micronaut.jms.activemq.classic.configuration.properties";
import { JMSConnectionFactory } from "java:io.micronaut.jms.annotations";
import { Singleton } from "java:jakarta.inject";
import { ActiveMQXAConnectionFactory } from "java:org.apache.activemq";
// end::imports[]

@Requires({ property: "spec.name", value: "CustomBrokerSpec" })
// tag::clazz[]
@Factory
export class ActiveMQXAConnectionBeanFactory {

    @JMSConnectionFactory("activeMQXAConnectionFactory")
    @Singleton
    createActiveMQXAConnectionFactory(amqConfig: ActiveMqClassicConfigurationProperties): ActiveMQXAConnectionFactory {
        return new ActiveMQXAConnectionFactory(amqConfig.getConnectionString());
    }
}
// end::clazz[]

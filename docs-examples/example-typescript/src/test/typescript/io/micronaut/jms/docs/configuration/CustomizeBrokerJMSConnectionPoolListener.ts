import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { BeanCreatedEvent, BeanCreatedEventListener } from "java:io.micronaut.context.event";
import { Singleton } from "java:jakarta.inject";
import { ConnectionFactory } from "java:jakarta.jms";
import { ActiveMQConnectionFactory } from "java:org.apache.activemq";
// end::imports[]

@Requires({ property: "spec.name", value: "CustomizeBrokerSpec" })
// tag::clazz[]
@Singleton
export class CustomizeBrokerJMSConnectionPoolListener implements BeanCreatedEventListener<ConnectionFactory> {

    onCreated(event: BeanCreatedEvent<ConnectionFactory>): ConnectionFactory {
        const connectionFactory = event.getBean();
        if (connectionFactory instanceof ActiveMQConnectionFactory) {
            connectionFactory.setUseAsyncSend(true);
        }
        return connectionFactory;
    }
}
// end::clazz[]

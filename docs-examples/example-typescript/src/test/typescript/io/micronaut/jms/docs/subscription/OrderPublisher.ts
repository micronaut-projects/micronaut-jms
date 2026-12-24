import { Requires } from "java:io.micronaut.context.annotation";
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSProducer, Topic } from "java:io.micronaut.jms.annotations";
import { MessageBody } from "java:io.micronaut.messaging.annotation";
import { provided } from "micronaut";

@Requires({ property: "spec.name", value: "DurableSubscriptionSpec" })
@JMSProducer(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME)
export abstract class OrderPublisher {

    @Topic("orders")
    publish(@MessageBody order: string): Promise<void> { return provided(); }
}

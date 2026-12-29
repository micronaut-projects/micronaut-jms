import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSProducer, MessagePriority, Queue } from "java:io.micronaut.jms.annotations";
import { JMSDeliveryMode } from "java:io.micronaut.jms.model";
import { MessageBody } from "java:io.micronaut.messaging.annotation";
import { provided, type int } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "DeliverySpec" })
// tag::clazz[]
@JMSProducer(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME)
export abstract class AlertProducer {

    @Queue({ value: "alerts", deliveryMode: JMSDeliveryMode.NON_PERSISTENT, priority: 7 }) // <1>
    send(@MessageBody alert: string): Promise<void> { return provided(); }

    @Queue({ value: "alerts", deliveryMode: JMSDeliveryMode.NON_PERSISTENT })
    sendWithPriority(@MessageBody alert: string, @MessagePriority priority: int): Promise<void> { return provided(); } // <2>
}
// end::clazz[]

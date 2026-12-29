import { Requires } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSListener, Queue } from "java:io.micronaut.jms.annotations";
import { JMSHeaders } from "java:io.micronaut.jms.model";
import { MessageBody, MessageHeader } from "java:io.micronaut.messaging.annotation";
import type { int } from "micronaut";

@Requires({ property: "spec.name", value: "DeliverySpec" })
@OneObject
@JMSListener(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME)
export class AlertListener {
    readonly received: string[] = [];

    @Queue("alerts")
    receive(@MessageBody alert: string,
            @MessageHeader(JMSHeaders.JMS_PRIORITY) priority: int,
            @MessageHeader(JMSHeaders.JMS_DELIVERY_MODE) deliveryMode: string): void {
        this.received.push(`${alert} ${priority} ${deliveryMode}`);
    }
}

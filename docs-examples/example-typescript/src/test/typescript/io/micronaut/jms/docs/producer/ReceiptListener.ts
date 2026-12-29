import { Requires } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSListener, Queue } from "java:io.micronaut.jms.annotations";
import { MessageBody } from "java:io.micronaut.messaging.annotation";

@Requires({ property: "spec.name", value: "AsyncProducerSpec" })
@OneObject
@JMSListener(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME)
export class ReceiptListener {
    readonly received: string[] = [];

    @Queue("receipts")
    receive(@MessageBody receipt: string): void {
        this.received.push(receipt);
    }
}

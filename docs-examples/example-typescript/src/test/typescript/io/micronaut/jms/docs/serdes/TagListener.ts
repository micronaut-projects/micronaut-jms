import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { OneObject } from "java:io.micronaut.context.typescript";
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSListener, Queue } from "java:io.micronaut.jms.annotations";
import { MessageBody } from "java:io.micronaut.messaging.annotation";
// end::imports[]

@Requires({ property: "spec.name", value: "SerdesSpec" })
// tag::clazz[]
@OneObject
@JMSListener(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME)
export class TagListener {
    readonly received: string[][] = [];

    @Queue({ value: "tags", deserializer: "csv" }) // <1>
    receive(@MessageBody tags: string[]): void {
        this.received.push(tags);
    }
}
// end::clazz[]

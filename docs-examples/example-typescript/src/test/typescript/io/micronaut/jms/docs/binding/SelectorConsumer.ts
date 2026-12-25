import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { OneObject } from "java:io.micronaut.context.typescript";
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSListener, Queue, Topic } from "java:io.micronaut.jms.annotations";
import { MessageBody } from "java:io.micronaut.messaging.annotation";
// end::imports[]

@Requires({ property: "spec.name", value: "SelectorSpec" })
// tag::clazz[]
@OneObject
@JMSListener(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME)
export class SelectorConsumer {
    readonly messageBodiesTrue: string[] = [];
    readonly messageBodiesFalse: string[] = [];
    readonly messageBodiesTopic: string[] = [];

    @Queue({ value: "selector_queue", messageSelector: "CustomBooleanHeader=true" })
    receive(@MessageBody body: string): void {
        this.messageBodiesTrue.push(body);
    }

    @Queue({ value: "selector_queue", messageSelector: "CustomBooleanHeader=false" })
    receive2(@MessageBody body: string): void {
        this.messageBodiesFalse.push(body);
    }

    @Topic({ value: "selector_topic", messageSelector: "CustomBooleanHeader=true" })
    receiveTopic(@MessageBody body: string): void {
        this.messageBodiesTopic.push(body);
    }
}
// end::clazz[]

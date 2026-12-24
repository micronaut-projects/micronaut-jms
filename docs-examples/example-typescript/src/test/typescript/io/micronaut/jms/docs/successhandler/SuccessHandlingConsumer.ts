import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { OneObject } from "java:io.micronaut.context.typescript";
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSListener, Queue } from "java:io.micronaut.jms.annotations";
import { MessageBody } from "java:io.micronaut.messaging.annotation";
import { AccumulatingSuccessHandler } from "./AccumulatingSuccessHandler";
import { CountingSuccessHandler } from "./CountingSuccessHandler";
// end::imports[]

@Requires({ property: "spec.name", value: "SuccessHandlingSpec" })
// tag::clazz[]
@OneObject
@JMSListener({ value: ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME, successHandlers: [AccumulatingSuccessHandler] }) // <1>
export class SuccessHandlingConsumer {
    readonly messages = new Set<string>();

    @Queue({ value: "success-queue", successHandlers: [CountingSuccessHandler] }) // <2>
    receive(@MessageBody message: string): void {
        this.messages.add(message);
    }
}
// end::clazz[]

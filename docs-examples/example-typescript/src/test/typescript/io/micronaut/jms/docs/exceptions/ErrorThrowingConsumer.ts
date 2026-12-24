import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { OneObject } from "java:io.micronaut.context.typescript";
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSListener, Queue } from "java:io.micronaut.jms.annotations";
import { MessageBody } from "java:io.micronaut.messaging.annotation";
import { AccumulatingErrorHandler } from "./AccumulatingErrorHandler";
import { CountingErrorHandler } from "./CountingErrorHandler";
// end::imports[]

@Requires({ property: "spec.name", value: "ErrorHandlingSpec" })
// tag::clazz[]
@OneObject
@JMSListener({ value: ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME, errorHandlers: [AccumulatingErrorHandler] }) // <1>
export class ErrorThrowingConsumer {
    readonly messages = new Set<string>();

    @Queue({ value: "error-queue", errorHandlers: [CountingErrorHandler] }) // <2>
    receive(@MessageBody message: string): void {
        if (message.toLowerCase() === "throw an error") {
            throw new Error("this is an error"); // <3>
        }
        this.messages.add(message);
    }
}
// end::clazz[]

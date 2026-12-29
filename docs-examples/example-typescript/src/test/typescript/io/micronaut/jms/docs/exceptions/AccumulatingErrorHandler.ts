import { Requires } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { JMSListenerErrorHandler } from "java:io.micronaut.jms.listener";
import { Singleton } from "java:jakarta.inject";
import { Message, Session } from "java:jakarta.jms";

@Requires({ property: "spec.name", value: "ErrorHandlingSpec" })
@OneObject
@Singleton
export class AccumulatingErrorHandler implements JMSListenerErrorHandler.Required {
    readonly exceptions: Error[] = [];

    handle(session: Session, message: Message, ex: Error): void {
        this.exceptions.push(ex);
    }
}

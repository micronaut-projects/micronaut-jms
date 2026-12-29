import { Requires } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { JMSListenerErrorHandler } from "java:io.micronaut.jms.listener";
import { Singleton } from "java:jakarta.inject";
import { Message, Session } from "java:jakarta.jms";
import type { int } from "micronaut";

@Requires({ property: "spec.name", value: "ErrorHandlingSpec" })
@OneObject
@Singleton
export class CountingErrorHandler implements JMSListenerErrorHandler.Required {
    count: int = 0;

    handle(session: Session, message: Message, ex: Error): void {
        this.count++;
    }
}

import { Requires } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { JMSListenerSuccessHandler } from "java:io.micronaut.jms.listener";
import { Singleton } from "java:jakarta.inject";
import { Message, Session } from "java:jakarta.jms";
import type { int } from "micronaut";

@Requires({ property: "spec.name", value: "SuccessHandlingSpec" })
@OneObject
@Singleton
export class CountingSuccessHandler implements JMSListenerSuccessHandler.Required {
    count: int = 0;

    handle(session: Session, message: Message): void {
        this.count++;
    }
}

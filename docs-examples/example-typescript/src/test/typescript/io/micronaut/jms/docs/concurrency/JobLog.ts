import { Requires } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Singleton } from "java:jakarta.inject";
import { Session } from "java:jakarta.jms";
import type { int } from "micronaut";

@Requires({ property: "spec.name", value: "ConcurrencySpec" })
@OneObject
@Singleton
export class JobLog {
    readonly sessions = new Set<Session>();
    processed: int = 0;

    processedOn(session: Session): void {
        this.sessions.add(session);
        this.processed++;
    }
}

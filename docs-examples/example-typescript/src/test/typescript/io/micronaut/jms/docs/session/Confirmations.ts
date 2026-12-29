import { Requires } from "java:io.micronaut.context.annotation";
import { OneObject } from "java:io.micronaut.context.typescript";
import { Singleton } from "java:jakarta.inject";

@Requires({ property: "spec.name", value: "SessionSpec" })
@OneObject
@Singleton
export class Confirmations {
    readonly received: string[] = [];

    add(confirmation: string): void {
        this.received.push(confirmation);
    }
}

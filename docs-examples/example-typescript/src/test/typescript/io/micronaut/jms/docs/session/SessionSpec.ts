import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { eventually } from "../Eventually";
import { OrderProducer } from "./OrderProducer";
import { Confirmations } from "./Confirmations";

@MicronautTest
@Property({ name: "spec.name", value: "SessionSpec" })
export class SessionSpec {
    @Inject private readonly producer!: OrderProducer;

    @Inject private readonly confirmations!: Confirmations;

    @Test
    async testReplyOnTheListenerSession(): Promise<void> {
        await this.producer.send("A1");

        await eventually(() => this.confirmations.received.length === 1);
        Assertions.assertEquals("confirmed A1", this.confirmations.received[0]);
    }
}

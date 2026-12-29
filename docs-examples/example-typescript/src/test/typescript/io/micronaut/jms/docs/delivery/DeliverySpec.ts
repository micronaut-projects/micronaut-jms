import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { eventually } from "../Eventually";
import { AlertProducer } from "./AlertProducer";
import { AlertListener } from "./AlertListener";

@MicronautTest
@Property({ name: "spec.name", value: "DeliverySpec" })
export class DeliverySpec {
    @Inject private readonly producer!: AlertProducer;

    @Inject private readonly listener!: AlertListener;

    @Test
    async testDeliveryModeAndPriority(): Promise<void> {
        await this.producer.send("disk full");
        await this.producer.sendWithPriority("cpu hot", 9);

        await eventually(() => this.listener.received.length === 2);
        Assertions.assertEquals(
            "cpu hot 9 NON_PERSISTENT,disk full 7 NON_PERSISTENT", [...this.listener.received].sort().join());
    }
}

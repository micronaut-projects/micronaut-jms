import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { eventually } from "../Eventually";
import { TagProducer } from "./TagProducer";
import { TagListener } from "./TagListener";

@MicronautTest
@Property({ name: "spec.name", value: "SerdesSpec" })
export class SerdesSpec {
    @Inject private readonly producer!: TagProducer;

    @Inject private readonly listener!: TagListener;

    @Test
    async theSerializerAndDeserializerOfTheDestinationAreUsed(): Promise<void> {
        await this.producer.send(["jms", "oracle"]);

        await eventually(() => this.listener.received.length === 1);
        Assertions.assertEquals("jms|oracle", [...this.listener.received[0]].join("|"));
    }
}

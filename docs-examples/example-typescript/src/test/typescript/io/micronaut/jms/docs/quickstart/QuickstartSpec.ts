import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { eventually } from "../Eventually";
import { TextProducer } from "./TextProducer";
import { TextConsumer } from "./TextConsumer";

@MicronautTest
@Property({ name: "spec.name", value: "QuickstartSpec" })
export class QuickstartSpec {
    @Inject private readonly textProducer!: TextProducer;

    @Inject private readonly textConsumer!: TextConsumer;

    @Test
    async testTextProducerAndConsumer(): Promise<void> {
        const { textProducer, textConsumer } = this;
        // tag::producer[]
        await textProducer.send("quickstart");
        // end::producer[]

        await eventually(() => textConsumer.messages.length === 1);
        Assertions.assertEquals("quickstart", textConsumer.messages[0]);
    }
}

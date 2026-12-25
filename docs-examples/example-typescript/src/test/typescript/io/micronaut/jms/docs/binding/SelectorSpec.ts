import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { eventually } from "../Eventually";
import { SelectorProducer } from "./SelectorProducer";
import { SelectorConsumer } from "./SelectorConsumer";

@MicronautTest
@Property({ name: "spec.name", value: "SelectorSpec" })
export class SelectorSpec {
    @Inject private readonly producer!: SelectorProducer;

    @Inject private readonly consumer!: SelectorConsumer;

    @Test
    async testQueue(): Promise<void> {
        await this.producer.sendQueue("test1", true);
        await this.producer.sendQueue("test2", true);
        await this.producer.sendQueue("test3", false);

        const { messageBodiesTrue, messageBodiesFalse } = this.consumer;
        await eventually(() => messageBodiesTrue.length === 2 && messageBodiesFalse.length === 1);
        Assertions.assertEquals("test1,test2", messageBodiesTrue.join());
        Assertions.assertEquals("test3", messageBodiesFalse.join());
    }

    @Test
    async testTopic(): Promise<void> {
        await this.producer.sendTopic("test1", false);
        await this.producer.sendTopic("test2", true);

        await eventually(() => this.consumer.messageBodiesTopic.length > 0);
        Assertions.assertEquals("test2", this.consumer.messageBodiesTopic.join());
    }
}

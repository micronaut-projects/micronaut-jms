import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { eventually } from "../Eventually";
import { SuccessHandlingProducer } from "./SuccessHandlingProducer";
import { SuccessHandlingConsumer } from "./SuccessHandlingConsumer";
import { CountingSuccessHandler } from "./CountingSuccessHandler";
import { AccumulatingSuccessHandler } from "./AccumulatingSuccessHandler";

@MicronautTest
@Property({ name: "spec.name", value: "SuccessHandlingSpec" })
export class SuccessHandlingSpec {
    @Inject private readonly producer!: SuccessHandlingProducer;

    @Inject private readonly consumer!: SuccessHandlingConsumer;

    @Inject private readonly countingHandler!: CountingSuccessHandler;

    @Inject private readonly accumulatingHandler!: AccumulatingSuccessHandler;

    @Test
    async testCustomSuccessHandlersAtTheMethodAndClassLevel(): Promise<void> {
        await this.producer.send("success message no. 1");
        await this.producer.send("success message no. 2");

        await eventually(() => this.countingHandler.count === 2 && this.accumulatingHandler.messages.length === 2);
        Assertions.assertEquals(2, this.consumer.messages.size);
    }
}

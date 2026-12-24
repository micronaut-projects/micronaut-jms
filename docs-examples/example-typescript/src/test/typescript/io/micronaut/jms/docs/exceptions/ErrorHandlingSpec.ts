import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { eventually } from "../Eventually";
import { ErrorHandlingProducer } from "./ErrorHandlingProducer";
import { ErrorThrowingConsumer } from "./ErrorThrowingConsumer";
import { CountingErrorHandler } from "./CountingErrorHandler";
import { AccumulatingErrorHandler } from "./AccumulatingErrorHandler";

@MicronautTest
@Property({ name: "spec.name", value: "ErrorHandlingSpec" })
export class ErrorHandlingSpec {
    @Inject private readonly producer!: ErrorHandlingProducer;

    @Inject private readonly consumer!: ErrorThrowingConsumer;

    @Inject private readonly countingHandler!: CountingErrorHandler;

    @Inject private readonly accumulatingHandler!: AccumulatingErrorHandler;

    @Test
    async testCustomErrorHandlersAtTheMethodAndClassLevel(): Promise<void> {
        await this.producer.send("throw an error");

        await eventually(() => this.countingHandler.count === 1 && this.accumulatingHandler.exceptions.length === 1);
        Assertions.assertEquals(0, this.consumer.messages.size);
    }
}

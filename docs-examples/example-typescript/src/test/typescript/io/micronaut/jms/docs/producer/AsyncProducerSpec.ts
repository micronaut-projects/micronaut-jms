import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { eventually } from "../Eventually";
import { ReceiptProducer } from "./ReceiptProducer";
import { ReceiptListener } from "./ReceiptListener";

@MicronautTest
@Property({ name: "spec.name", value: "AsyncProducerSpec" })
export class AsyncProducerSpec {
    @Inject private readonly producer!: ReceiptProducer;

    @Inject private readonly listener!: ReceiptListener;

    @Test
    async producerMethodsCanReturnAPromiseOrAnAsyncIterable(): Promise<void> {
        const { producer, listener } = this;
        await producer.sendAsync("receipt 1");
        await eventually(() => listener.received.length === 1);

        const sending = producer.sendReactive("receipt 2");
        await new Promise<void>(resolve => setTimeout(resolve, 500));
        Assertions.assertEquals("receipt 1", listener.received.join(), "the message is sent once it is read");

        for await (const nothing of sending) {
            throw new Error("Should never be called");
        }
        await eventually(() => listener.received.length === 2);
        Assertions.assertEquals("receipt 1,receipt 2", listener.received.join());
    }
}

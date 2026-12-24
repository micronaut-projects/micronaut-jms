import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { eventually } from "../Eventually";
import { MapProducer } from "./MapProducer";
import { MapConsumer } from "./MapConsumer";

@MicronautTest
@Property({ name: "spec.name", value: "BindingSpec" })
export class BindingSpec {
    @Inject private readonly producer!: MapProducer;

    @Inject private readonly consumer!: MapConsumer;

    @Test
    async testMapProducerAndConsumerWithHeaders(): Promise<void> {
        const timestamp = Date.now();
        await this.producer.send(
            new Map<string, any>([["foo", 123], ["bar", true]]),
            "correlation",
            "text",
            true,
            12,
            1234,
            123456789,
            timestamp,
            0.5,
            0.1
        );

        await eventually(() => this.consumer.messages.length === 1);
        const [body] = this.consumer.messageBodies;
        Assertions.assertEquals("2|123|true", `${body.size}|${body.get("foo")}|${body.get("bar")}`);
        const [headers] = this.consumer.messageHeaders;
        Assertions.assertEquals("correlation", headers.get("JMSCorrelationID"));
        Assertions.assertEquals("queue://queue_map", `${headers.get("JMSDestination")}`);
        Assertions.assertNull(headers.get("JMSReplyTo"));
        Assertions.assertEquals(
            `text|true|12|1234|123456789|${timestamp}|0.5|0.1`,
            ["String", "Boolean", "Byte", "Short", "Integer", "Long", "Float", "Double"]
                .map(type => headers.get(`Custom${type}Header`)).join("|")
        );
        Assertions.assertEquals(headers.get("JMSMessageID"), this.consumer.messages[0].getJMSMessageID());
    }
}

import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { eventually } from "../Eventually";
import { OrderPublisher } from "./OrderPublisher";
import { AuditListener } from "./AuditListener";

@MicronautTest
@Property({ name: "spec.name", value: "DurableSubscriptionSpec" })
export class DurableSubscriptionSpec {
    @Inject private readonly publisher!: OrderPublisher;

    @Inject private readonly listener!: AuditListener;

    @Test
    async durableSubscriberReceivesPublishedMessages(): Promise<void> {
        await this.publisher.publish("order-1");
        await this.publisher.publish("order-2");

        await eventually(() => this.listener.audited.length === 2);
        Assertions.assertEquals("order-1,order-2", this.listener.audited.join());
    }
}

import { ApplicationContext } from "java:io.micronaut.context";
import { Property } from "java:io.micronaut.context.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { ActiveMQConnectionFactory } from "java:org.apache.activemq";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { eventually } from "../Eventually";
import { OrderPublisher } from "./OrderPublisher";
import { AuditListener } from "./AuditListener";

@MicronautTest
@Property({ name: "spec.name", value: "DurableSubscriptionSpec" })
export class DurableSubscriptionSpec {
    @Inject private readonly publisher!: OrderPublisher;

    @Inject private readonly connectionFactory!: ActiveMQConnectionFactory;

    @Test
    async durableSubscriberReceivesMessagesPublishedWhileItWasDisconnected(): Promise<void> {
        // The connection of the publisher keeps the broker running, and this message is older than the subscription
        await this.publisher.publish("order-0");
        Assertions.assertEquals("order-1", await this.auditedAfter(() => this.publisher.publish("order-1")));

        await this.publisher.publish("order-2");
        Assertions.assertEquals("order-2,order-3", await this.auditedAfter(() => this.publisher.publish("order-3")));
    }

    /** Runs an application with the listener, and returns what it audited up to the last order that is published. */
    private async auditedAfter(publish: () => Promise<void>): Promise<string> {
        const context = ApplicationContext.run(new Map<string, any>([
            ["spec.name", "AuditListener"],
            ["micronaut.jms.activemq.classic.connection-string", this.connectionFactory.getBrokerURL()]
        ]), "test");
        try {
            const listener = context.getBean(AuditListener);
            await publish();
            await eventually(() => listener.audited.length > 0);
            await new Promise<void>(resolve => setTimeout(resolve, 500));
            return listener.audited.join();
        } finally {
            context.close();
        }
    }
}

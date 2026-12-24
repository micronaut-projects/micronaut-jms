import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { OneObject } from "java:io.micronaut.context.typescript";
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSListener, Topic } from "java:io.micronaut.jms.annotations";
import { MessageBody } from "java:io.micronaut.messaging.annotation";
// end::imports[]

@Requires({ property: "spec.name", value: "DurableSubscriptionSpec" })
// tag::clazz[]
@OneObject
@JMSListener(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME)
export class AuditListener {
    readonly audited: string[] = [];

    @Topic({ value: "orders", subscription: "order-audit", durable: true }) // <1>
    audit(@MessageBody order: string): void {
        this.audited.push(order);
    }
}
// end::clazz[]

import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSListener, Queue } from "java:io.micronaut.jms.annotations";
import { MessageBody } from "java:io.micronaut.messaging.annotation";
import { TaskExecutors } from "java:io.micronaut.scheduling";
import { ExecuteOn } from "java:io.micronaut.scheduling.annotation";
import { Session } from "java:jakarta.jms";
import { Confirmations } from "./Confirmations";
// end::imports[]

@Requires({ property: "spec.name", value: "SessionSpec" })
// tag::clazz[]
@JMSListener(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME)
export class OrderListener {

    constructor(private readonly confirmations: Confirmations) {
    }

    @Queue({ value: "orders", transacted: true })
    @ExecuteOn(TaskExecutors.BLOCKING)
    receive(@MessageBody order: string, session: Session): void { // <1>
        const producer = session.createProducer(session.createQueue("order_confirmations")); // <2>
        try {
            producer.send(session.createTextMessage(`confirmed ${order}`));
        } finally {
            producer.close();
        }
    }

    @Queue("order_confirmations")
    confirmed(@MessageBody confirmation: string): void {
        this.confirmations.add(confirmation);
    }
}
// end::clazz[]

import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSProducer, Queue } from "java:io.micronaut.jms.annotations";
import { MessageBody } from "java:io.micronaut.messaging.annotation";
import { provided } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "AsyncProducerSpec" })
// tag::clazz[]
@JMSProducer(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME)
export abstract class ReceiptProducer {

    @Queue("receipts")
    sendAsync(@MessageBody receipt: string): Promise<void> { return provided(); } // <1>

    @Queue("receipts")
    sendReactive(@MessageBody receipt: string): AsyncIterable<void> { return provided(); } // <2>
}
// end::clazz[]

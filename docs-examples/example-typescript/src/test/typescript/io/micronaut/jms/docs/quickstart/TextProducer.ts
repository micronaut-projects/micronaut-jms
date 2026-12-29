import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSProducer, Queue } from "java:io.micronaut.jms.annotations";
import { MessageBody } from "java:io.micronaut.messaging.annotation";
import { provided } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "QuickstartSpec" })
// tag::clazz[]
@JMSProducer(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME) // <1>
export abstract class TextProducer {

    @Queue("queue_text") // <2>
    send(@MessageBody body: string): Promise<void> { return provided(); } // <3>
}
// end::clazz[]

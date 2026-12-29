import { Requires } from "java:io.micronaut.context.annotation";
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSProducer, Queue } from "java:io.micronaut.jms.annotations";
import { MessageBody } from "java:io.micronaut.messaging.annotation";
import { provided } from "micronaut";

@Requires({ property: "spec.name", value: "ErrorHandlingSpec" })
@JMSProducer(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME)
export abstract class ErrorHandlingProducer {

    @Queue("error-queue")
    send(@MessageBody body: string): Promise<void> { return provided(); }
}

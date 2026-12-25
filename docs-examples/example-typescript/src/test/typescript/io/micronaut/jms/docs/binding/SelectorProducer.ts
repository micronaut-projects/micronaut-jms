import { Requires } from "java:io.micronaut.context.annotation";
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSProducer, Queue, Topic } from "java:io.micronaut.jms.annotations";
import { MessageBody, MessageHeader } from "java:io.micronaut.messaging.annotation";
import { provided } from "micronaut";

@Requires({ property: "spec.name", value: "SelectorSpec" })
@JMSProducer(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME)
export abstract class SelectorProducer {

    @Queue("selector_queue")
    sendQueue(@MessageBody body: string,
              @MessageHeader("CustomBooleanHeader") booleanHeader: boolean): Promise<void> { return provided(); }

    @Topic("selector_topic")
    sendTopic(@MessageBody body: string,
              @MessageHeader("CustomBooleanHeader") booleanHeader: boolean): Promise<void> { return provided(); }
}

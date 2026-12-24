import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSProducer, Queue } from "java:io.micronaut.jms.annotations";
import { JMSHeaders } from "java:io.micronaut.jms.model";
import { MessageBody, MessageHeader } from "java:io.micronaut.messaging.annotation";
import { provided, type int, type long } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "BindingSpec" })
// tag::clazz[]
@JMSProducer(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME)
export abstract class MapProducer {

    @Queue("queue_map")
    send(@MessageBody body: Map<string, any>,
         @MessageHeader(JMSHeaders.JMS_CORRELATION_ID) correlationId: string | null,
         @MessageHeader("CustomStringHeader") stringHeader: string | null,
         @MessageHeader("CustomBooleanHeader") booleanHeader: boolean,
         @MessageHeader("CustomByteHeader") byteHeader: int,
         @MessageHeader("CustomShortHeader") shortHeader: int,
         @MessageHeader("CustomIntegerHeader") intHeader: int,
         @MessageHeader("CustomLongHeader") longHeader: long,
         @MessageHeader("CustomFloatHeader") floatHeader: number,
         @MessageHeader("CustomDoubleHeader") doubleHeader: number): Promise<void> { return provided(); }
}
// end::clazz[]

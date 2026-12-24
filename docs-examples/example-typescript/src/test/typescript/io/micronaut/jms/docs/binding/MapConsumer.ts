import { Requires } from "java:io.micronaut.context.annotation";
// tag::imports[]
import { OneObject } from "java:io.micronaut.context.typescript";
import { ActiveMqClassicConfiguration } from "java:io.micronaut.jms.activemq.classic.configuration";
import { JMSListener, Message, Queue } from "java:io.micronaut.jms.annotations";
import { JMSHeaders } from "java:io.micronaut.jms.model";
import { MessageBody, MessageHeader } from "java:io.micronaut.messaging.annotation";
import { Destination, Message as JmsMessage } from "java:jakarta.jms";
import type { int, long } from "micronaut";
// end::imports[]

@Requires({ property: "spec.name", value: "BindingSpec" })
// tag::clazz[]
@OneObject
@JMSListener(ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME)
export class MapConsumer {
    readonly messageBodies: Map<string, any>[] = [];
    readonly messageHeaders: Map<string, any>[] = [];
    readonly messages: JmsMessage[] = [];

    @Queue("queue_map")
    receive(@MessageBody body: Map<string, any>,
            @Message message: JmsMessage,
            @MessageHeader(JMSHeaders.JMS_CORRELATION_ID) correlationId: string | null,
            @MessageHeader(JMSHeaders.JMS_DELIVERY_MODE) deliveryMode: int,
            @MessageHeader(JMSHeaders.JMS_DESTINATION) destination: Destination,
            @MessageHeader(JMSHeaders.JMS_EXPIRATION) expiration: long,
            @MessageHeader(JMSHeaders.JMS_MESSAGE_ID) messageId: string,
            @MessageHeader(JMSHeaders.JMS_PRIORITY) priority: int,
            @MessageHeader(JMSHeaders.JMS_REDELIVERED) redelivered: boolean,
            @MessageHeader(JMSHeaders.JMS_REPLY_TO) replyTo: Destination | null,
            @MessageHeader(JMSHeaders.JMS_TIMESTAMP) timestamp: long,
            @MessageHeader(JMSHeaders.JMS_TYPE) type: string | null,
            @MessageHeader("CustomStringHeader") stringHeader: string | null,
            @MessageHeader("CustomBooleanHeader") booleanHeader: boolean,
            @MessageHeader("CustomByteHeader") byteHeader: int,
            @MessageHeader("CustomShortHeader") shortHeader: int,
            @MessageHeader("CustomIntegerHeader") intHeader: int,
            @MessageHeader("CustomLongHeader") longHeader: long,
            @MessageHeader("CustomFloatHeader") floatHeader: number,
            @MessageHeader("CustomDoubleHeader") doubleHeader: number): void {
        this.messageHeaders.push(new Map<string, any>([
            [JMSHeaders.JMS_CORRELATION_ID, correlationId],
            [JMSHeaders.JMS_DELIVERY_MODE, deliveryMode],
            [JMSHeaders.JMS_DESTINATION, destination],
            [JMSHeaders.JMS_EXPIRATION, expiration],
            [JMSHeaders.JMS_MESSAGE_ID, messageId],
            [JMSHeaders.JMS_PRIORITY, priority],
            [JMSHeaders.JMS_REDELIVERED, redelivered],
            [JMSHeaders.JMS_REPLY_TO, replyTo],
            [JMSHeaders.JMS_TIMESTAMP, timestamp],
            [JMSHeaders.JMS_TYPE, type],
            ["CustomStringHeader", stringHeader],
            ["CustomBooleanHeader", booleanHeader],
            ["CustomByteHeader", byteHeader],
            ["CustomShortHeader", shortHeader],
            ["CustomIntegerHeader", intHeader],
            ["CustomLongHeader", longHeader],
            ["CustomFloatHeader", floatHeader],
            ["CustomDoubleHeader", doubleHeader]
        ]));
        this.messageBodies.push(body);
        this.messages.push(message);
    }
}
// end::clazz[]

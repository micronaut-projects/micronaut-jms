package io.micronaut.jms.docs.binding

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSListener, Message, Queue}
import io.micronaut.jms.model.JMSHeaders.*
import io.micronaut.messaging.annotation.{MessageBody, MessageHeader}
import jakarta.jms.Destination
import org.jspecify.annotations.Nullable

import java.util.concurrent.CopyOnWriteArrayList
// end::imports[]

@Requires(property = "spec.name", value = "BindingSpec")
// tag::clazz[]
@JMSListener(CONNECTION_FACTORY_BEAN_NAME)
class MapConsumer:

  val messageBodies = CopyOnWriteArrayList[java.util.Map[String, java.io.Serializable]]()
  val messageHeaders = CopyOnWriteArrayList[Map[String, Any]]()
  val messages = CopyOnWriteArrayList[jakarta.jms.Message]()

  @Queue("queue_map")
  def receive(
    @MessageBody body: java.util.Map[String, java.io.Serializable],
    @Message message: jakarta.jms.Message,
    @MessageHeader(JMS_CORRELATION_ID) @Nullable correlationId: String,
    @MessageHeader(JMS_DELIVERY_MODE) deliveryMode: Int,
    @MessageHeader(JMS_DESTINATION) destination: Destination,
    @MessageHeader(JMS_EXPIRATION) expiration: Long,
    @MessageHeader(JMS_MESSAGE_ID) messageId: String,
    @MessageHeader(JMS_PRIORITY) priority: Int,
    @MessageHeader(JMS_REDELIVERED) redelivered: Boolean,
    @MessageHeader(JMS_REPLY_TO) @Nullable replyTo: Destination,
    @MessageHeader(JMS_TIMESTAMP) timestamp: Long,
    @MessageHeader(JMS_TYPE) @Nullable `type`: String,
    @MessageHeader("CustomStringHeader") @Nullable stringHeader: String,
    @MessageHeader("CustomBooleanHeader") booleanHeader: Boolean,
    @MessageHeader("CustomByteHeader") byteHeader: Byte,
    @MessageHeader("CustomShortHeader") shortHeader: Short,
    @MessageHeader("CustomIntegerHeader") intHeader: Int,
    @MessageHeader("CustomLongHeader") longHeader: Long,
    @MessageHeader("CustomFloatHeader") floatHeader: Float,
    @MessageHeader("CustomDoubleHeader") doubleHeader: Double
  ): Unit =
    messageHeaders.add(Map(
      JMS_CORRELATION_ID -> correlationId,
      JMS_DELIVERY_MODE -> deliveryMode,
      JMS_DESTINATION -> destination,
      JMS_EXPIRATION -> expiration,
      JMS_MESSAGE_ID -> messageId,
      JMS_PRIORITY -> priority,
      JMS_REDELIVERED -> redelivered,
      JMS_REPLY_TO -> replyTo,
      JMS_TIMESTAMP -> timestamp,
      JMS_TYPE -> `type`,
      "CustomStringHeader" -> stringHeader,
      "CustomBooleanHeader" -> booleanHeader,
      "CustomByteHeader" -> byteHeader,
      "CustomShortHeader" -> shortHeader,
      "CustomIntegerHeader" -> intHeader,
      "CustomLongHeader" -> longHeader,
      "CustomFloatHeader" -> floatHeader,
      "CustomDoubleHeader" -> doubleHeader
    ))
    messageBodies.add(body)
    messages.add(message)
// end::clazz[]

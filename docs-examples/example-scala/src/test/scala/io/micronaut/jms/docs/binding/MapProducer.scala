package io.micronaut.jms.docs.binding

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSProducer, Queue}
import io.micronaut.jms.model.JMSHeaders.JMS_CORRELATION_ID
import io.micronaut.messaging.annotation.{MessageBody, MessageHeader}
import org.jspecify.annotations.Nullable
// end::imports[]

@Requires(property = "spec.name", value = "BindingSpec")
// tag::clazz[]
@JMSProducer(CONNECTION_FACTORY_BEAN_NAME)
trait MapProducer:

  @Queue("queue_map")
  def send(
    @MessageBody body: java.util.Map[String, java.io.Serializable],
    @MessageHeader(JMS_CORRELATION_ID) @Nullable correlationId: String,
    @MessageHeader("CustomStringHeader") @Nullable stringHeader: String,
    @MessageHeader("CustomBooleanHeader") booleanHeader: Boolean,
    @MessageHeader("CustomByteHeader") byteHeader: Byte,
    @MessageHeader("CustomShortHeader") shortHeader: Short,
    @MessageHeader("CustomIntegerHeader") intHeader: Int,
    @MessageHeader("CustomLongHeader") longHeader: Long,
    @MessageHeader("CustomFloatHeader") floatHeader: Float,
    @MessageHeader("CustomDoubleHeader") doubleHeader: Double
  ): Unit
// end::clazz[]

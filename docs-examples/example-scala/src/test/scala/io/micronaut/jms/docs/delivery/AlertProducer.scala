package io.micronaut.jms.docs.delivery

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSProducer, MessagePriority, Queue}
import io.micronaut.jms.model.JMSDeliveryMode
import io.micronaut.messaging.annotation.MessageBody
// end::imports[]

@Requires(property = "spec.name", value = "DeliverySpec")
// tag::clazz[]
@JMSProducer(CONNECTION_FACTORY_BEAN_NAME)
trait AlertProducer:

  @Queue(value = "alerts", deliveryMode = JMSDeliveryMode.NON_PERSISTENT, priority = 7) // <1>
  def send(@MessageBody alert: String): Unit

  @Queue(value = "alerts", deliveryMode = JMSDeliveryMode.NON_PERSISTENT)
  def sendWithPriority(@MessageBody alert: String, @MessagePriority priority: Int): Unit // <2>
// end::clazz[]

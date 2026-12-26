package io.micronaut.jms.docs.delivery

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSListener, Queue}
import io.micronaut.jms.model.JMSHeaders.{JMS_DELIVERY_MODE, JMS_PRIORITY}
import io.micronaut.messaging.annotation.{MessageBody, MessageHeader}

import java.util.concurrent.CopyOnWriteArrayList
// end::imports[]

@Requires(property = "spec.name", value = "DeliverySpec")
// tag::clazz[]
@JMSListener(CONNECTION_FACTORY_BEAN_NAME)
class AlertListener:

  val received = CopyOnWriteArrayList[String]()

  @Queue("alerts")
  def receive(
    @MessageBody alert: String,
    @MessageHeader(JMS_PRIORITY) priority: Int,
    @MessageHeader(JMS_DELIVERY_MODE) deliveryMode: String
  ): Unit =
    received.add(s"$alert $priority $deliveryMode")
// end::clazz[]

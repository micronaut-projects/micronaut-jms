package io.micronaut.jms.docs.binding

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSProducer, Queue, Topic}
import io.micronaut.messaging.annotation.{MessageBody, MessageHeader}
// end::imports[]

@Requires(property = "spec.name", value = "SelectorSpec")
// tag::clazz[]
@JMSProducer(CONNECTION_FACTORY_BEAN_NAME)
trait SelectorProducer:

  @Queue("selector_queue")
  def sendQueue(@MessageBody body: String, @MessageHeader("CustomBooleanHeader") booleanHeader: Boolean): Unit

  @Topic("selector_topic")
  def sendTopic(@MessageBody body: String, @MessageHeader("CustomBooleanHeader") booleanHeader: Boolean): Unit
// end::clazz[]

package io.micronaut.jms.docs.binding

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSListener, Queue, Topic}
import io.micronaut.messaging.annotation.MessageBody

import java.util.concurrent.CopyOnWriteArrayList
// end::imports[]

@Requires(property = "spec.name", value = "SelectorSpec")
// tag::clazz[]
@JMSListener(CONNECTION_FACTORY_BEAN_NAME)
class SelectorConsumer:

  val messageBodiesTrue = CopyOnWriteArrayList[String]()
  val messageBodiesFalse = CopyOnWriteArrayList[String]()
  val messageBodiesTopic = CopyOnWriteArrayList[String]()

  @Queue(value = "selector_queue", messageSelector = "CustomBooleanHeader=true")
  def receive(@MessageBody body: String): Unit =
    messageBodiesTrue.add(body)

  @Queue(value = "selector_queue", messageSelector = "CustomBooleanHeader=false")
  def receive2(@MessageBody body: String): Unit =
    messageBodiesFalse.add(body)

  @Topic(value = "selector_topic", messageSelector = "CustomBooleanHeader=true")
  def receiveTopic(@MessageBody body: String): Unit =
    messageBodiesTopic.add(body)
// end::clazz[]

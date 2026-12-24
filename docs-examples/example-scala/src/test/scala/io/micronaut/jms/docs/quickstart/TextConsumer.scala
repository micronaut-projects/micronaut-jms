package io.micronaut.jms.docs.quickstart

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSListener, Queue}
import io.micronaut.messaging.annotation.MessageBody

import java.util.concurrent.CopyOnWriteArrayList
// end::imports[]

@Requires(property = "spec.name", value = "QuickstartSpec")
// tag::clazz[]
@JMSListener(CONNECTION_FACTORY_BEAN_NAME) // <1>
class TextConsumer:

  val messages = CopyOnWriteArrayList[String]()

  @Queue("queue_text") // <2>
  def receive(@MessageBody body: String): Unit = // <3>
    messages.add(body)
// end::clazz[]

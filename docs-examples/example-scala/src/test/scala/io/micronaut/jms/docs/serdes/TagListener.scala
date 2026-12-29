package io.micronaut.jms.docs.serdes

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSListener, Queue}
import io.micronaut.messaging.annotation.MessageBody

import java.util.concurrent.CopyOnWriteArrayList
// end::imports[]

@Requires(property = "spec.name", value = "SerdesSpec")
// tag::clazz[]
@JMSListener(CONNECTION_FACTORY_BEAN_NAME)
class TagListener:

  val received = CopyOnWriteArrayList[List[String]]()

  @Queue(value = "tags", deserializer = "csv") // <1>
  def receive(@MessageBody tags: List[String]): Unit =
    received.add(tags)
// end::clazz[]

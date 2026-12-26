package io.micronaut.jms.docs.serdes

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSProducer, Queue}
import io.micronaut.messaging.annotation.MessageBody
// end::imports[]

@Requires(property = "spec.name", value = "SerdesSpec")
// tag::clazz[]
@JMSProducer(CONNECTION_FACTORY_BEAN_NAME)
trait TagProducer:

  @Queue(value = "tags", serializer = "csv") // <1>
  def send(@MessageBody tags: List[String]): Unit
// end::clazz[]

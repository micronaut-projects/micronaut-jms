package io.micronaut.jms.docs.session

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSProducer, Queue}
import io.micronaut.messaging.annotation.MessageBody
// end::imports[]

@Requires(property = "spec.name", value = "SessionSpec")
// tag::clazz[]
@JMSProducer(CONNECTION_FACTORY_BEAN_NAME)
trait OrderProducer:

  @Queue("orders")
  def send(@MessageBody order: String): Unit
// end::clazz[]

package io.micronaut.jms.docs.concurrency

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSProducer, Queue}
import io.micronaut.messaging.annotation.MessageBody
// end::imports[]

@Requires(property = "spec.name", value = "ConcurrencySpec")
// tag::clazz[]
@JMSProducer(CONNECTION_FACTORY_BEAN_NAME)
trait JobProducer:

  @Queue(value = "jobs", transacted = true) // <1>
  def submit(@MessageBody job: String): Unit
// end::clazz[]

package io.micronaut.jms.docs.subscription

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSListener, Topic}
import io.micronaut.messaging.annotation.MessageBody

import java.util.concurrent.CopyOnWriteArrayList
// end::imports[]

@Requires(property = "spec.name", value = "DurableSubscriptionSpec")
@Requires(property = "audit.enabled", value = "true")
// tag::clazz[]
@JMSListener(CONNECTION_FACTORY_BEAN_NAME)
class AuditListener:

  val audited = CopyOnWriteArrayList[String]()

  @Topic(value = "orders", subscription = "order-audit", durable = true) // <1>
  def audit(@MessageBody order: String): Unit =
    audited.add(order)
// end::clazz[]

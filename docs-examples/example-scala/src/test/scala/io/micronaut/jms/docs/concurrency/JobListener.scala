package io.micronaut.jms.docs.concurrency

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSListener, Queue}
import io.micronaut.messaging.annotation.MessageBody
import jakarta.jms.Session

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
// end::imports[]

@Requires(property = "spec.name", value = "ConcurrencySpec")
// tag::clazz[]
@JMSListener(CONNECTION_FACTORY_BEAN_NAME)
class JobListener:

  val sessions = ConcurrentHashMap.newKeySet[Session]()
  val processed = AtomicInteger()

  @Queue(value = "jobs", consumers = 3) // <1>
  def process(@MessageBody job: String, session: Session): Unit =
    sessions.add(session) // <2>
    Thread.sleep(50)
    processed.incrementAndGet()
// end::clazz[]

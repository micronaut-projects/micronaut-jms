package io.micronaut.jms.docs.successhandler

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSListener, Queue}
import io.micronaut.jms.listener.JMSListenerSuccessHandler
import io.micronaut.messaging.annotation.MessageBody
import jakarta.inject.Singleton
import jakarta.jms.{Message, Session}

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
// end::imports[]

@Requires(property = "spec.name", value = "SuccessHandlingSpec")
// tag::clazz[]
@JMSListener(value = CONNECTION_FACTORY_BEAN_NAME, successHandlers = Array(classOf[AccumulatingSuccessHandler])) // <1>
class SuccessHandlingConsumer:

  val messages = CopyOnWriteArrayList[String]()

  @Queue(value = "success-queue", successHandlers = Array(classOf[CountingSuccessHandler])) // <2>
  def receive(@MessageBody message: String): Unit =
    messages.add(message)
// end::clazz[]

@Requires(property = "spec.name", value = "SuccessHandlingSpec")
@Singleton
class CountingSuccessHandler extends JMSListenerSuccessHandler:

  val count = AtomicInteger()

  override def handle(session: Session, message: Message): Unit =
    count.incrementAndGet()

@Requires(property = "spec.name", value = "SuccessHandlingSpec")
@Singleton
class AccumulatingSuccessHandler extends JMSListenerSuccessHandler:

  val messages = CopyOnWriteArrayList[Message]()

  override def handle(session: Session, message: Message): Unit =
    messages.add(message)

  override def getOrder: Int = 200

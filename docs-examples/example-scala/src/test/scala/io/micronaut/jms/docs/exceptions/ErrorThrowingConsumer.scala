package io.micronaut.jms.docs.exceptions

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSListener, Queue}
import io.micronaut.jms.listener.JMSListenerErrorHandler
import io.micronaut.messaging.annotation.MessageBody
import jakarta.inject.Singleton
import jakarta.jms.{Message, Session}

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
// end::imports[]

@Requires(property = "spec.name", value = "ErrorHandlingSpec")
// tag::clazz[]
@JMSListener(value = CONNECTION_FACTORY_BEAN_NAME, errorHandlers = Array(classOf[AccumulatingErrorHandler])) // <1>
class ErrorThrowingConsumer:

  val messages = CopyOnWriteArrayList[String]()

  @Queue(value = "error-queue", errorHandlers = Array(classOf[CountingErrorHandler])) // <2>
  def receive(@MessageBody message: String): Unit =
    if message.equalsIgnoreCase("throw an error") then throw RuntimeException("this is an error") // <3>
    messages.add(message)
// end::clazz[]

@Requires(property = "spec.name", value = "ErrorHandlingSpec")
@Singleton
class CountingErrorHandler extends JMSListenerErrorHandler:

  val count = AtomicInteger()

  override def handle(session: Session, message: Message, ex: Throwable): Unit =
    count.incrementAndGet()

@Requires(property = "spec.name", value = "ErrorHandlingSpec")
@Singleton
class AccumulatingErrorHandler extends JMSListenerErrorHandler:

  val exceptions = CopyOnWriteArrayList[Throwable]()

  override def handle(session: Session, message: Message, ex: Throwable): Unit =
    exceptions.add(ex)

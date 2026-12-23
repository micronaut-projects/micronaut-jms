package io.micronaut.jms.docs

import io.micronaut.context.ApplicationContext
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import jakarta.jms.{Message, Session}
import org.apache.activemq.ActiveMQConnectionFactory
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.{AfterEach, BeforeEach}

import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Runs the application of a test with an embedded broker of its own, and reads the messages it sent. */
abstract class AbstractJmsSpec:

  protected var applicationContext: ApplicationContext = scala.compiletime.uninitialized

  @BeforeEach
  def setup(): Unit =
    applicationContext = ApplicationContext.run(configuration.asJava, "test")

  @AfterEach
  def cleanup(): Unit =
    if applicationContext != null then applicationContext.close()

  protected def configuration: Map[String, Object] = Map(
    "micronaut.jms.activemq.classic.connectionString" -> s"vm://${UUID.randomUUID()}?broker.persistent=false",
    "micronaut.jms.activemq.classic.enabled" -> "true",
    "micronaut.jms.activemq.classic.username" -> "activemq",
    "micronaut.jms.activemq.classic.password" -> "activemq",
    "spec.name" -> getClass.getSimpleName
  )

  /** Takes the next messages of a queue and applies the function to each of them. */
  protected def receive[T](queue: String, count: Int)(read: Message => T): Seq[T] =
    val connectionFactory =
      applicationContext.getBean(classOf[ActiveMQConnectionFactory], Qualifiers.byName(CONNECTION_FACTORY_BEAN_NAME))
    Using.Manager { use =>
      val connection = use(connectionFactory.createConnection())
      connection.start()
      val session = use(connection.createSession(false, Session.AUTO_ACKNOWLEDGE))
      val consumer = use(session.createConsumer(session.createQueue(queue)))
      Seq.fill(count)(Option(consumer.receive(10_000)).map(read).getOrElse(fail(s"No message in $queue")))
    }.get

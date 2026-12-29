package io.micronaut.jms.docs

import io.micronaut.context.ApplicationContext
import org.junit.jupiter.api.{AfterEach, BeforeEach}

import java.util.UUID
import scala.jdk.CollectionConverters.*

/** Runs the application of a test with an embedded broker of its own. */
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

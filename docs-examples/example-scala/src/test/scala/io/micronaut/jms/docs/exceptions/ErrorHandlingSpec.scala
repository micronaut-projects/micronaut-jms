package io.micronaut.jms.docs.exceptions

import io.micronaut.jms.docs.AbstractJmsSpec
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

import java.util.concurrent.TimeUnit.SECONDS

class ErrorHandlingSpec extends AbstractJmsSpec:

  @Test
  def testCustomErrorHandlersAtTheMethodAndClassLevel(): Unit =
    val consumer = applicationContext.getBean(classOf[ErrorThrowingConsumer])
    val errorHandler = applicationContext.getBean(classOf[CountingErrorHandler])
    val classLevelErrorHandler = applicationContext.getBean(classOf[AccumulatingErrorHandler])

    applicationContext.getBean(classOf[ErrorHandlingProducer]).send("throw an error")

    await().atMost(20, SECONDS)
      .until(() => errorHandler.count.get == 1 && classLevelErrorHandler.exceptions.size == 1)
    assertTrue(consumer.messages.isEmpty)

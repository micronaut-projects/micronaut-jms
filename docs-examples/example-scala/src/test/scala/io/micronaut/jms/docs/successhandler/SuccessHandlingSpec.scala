package io.micronaut.jms.docs.successhandler

import io.micronaut.jms.docs.AbstractJmsSpec
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test

import java.util.concurrent.TimeUnit.SECONDS

class SuccessHandlingSpec extends AbstractJmsSpec:

  @Test
  def testCustomSuccessHandlersAtTheMethodAndClassLevel(): Unit =
    val producer = applicationContext.getBean(classOf[SuccessHandlingProducer])
    val consumer = applicationContext.getBean(classOf[SuccessHandlingConsumer])
    val successHandler = applicationContext.getBean(classOf[CountingSuccessHandler])
    val classLevelSuccessHandler = applicationContext.getBean(classOf[AccumulatingSuccessHandler])

    producer.send("success message no. 1")
    producer.send("success message no. 2")

    await().atMost(20, SECONDS).until { () =>
      consumer.messages.size == 2 && successHandler.count.get == 2 && classLevelSuccessHandler.messages.size == 2
    }

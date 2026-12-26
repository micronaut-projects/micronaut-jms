package io.micronaut.jms.docs.binding

import io.micronaut.jms.docs.AbstractJmsSpec
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test

import java.util.concurrent.TimeUnit.SECONDS

class SelectorSpec extends AbstractJmsSpec:

  @Test
  def testQueue(): Unit =
    val producer = applicationContext.getBean(classOf[SelectorProducer])
    producer.sendQueue("test1", true)
    producer.sendQueue("test2", true)
    producer.sendQueue("test3", false)

    val consumer = applicationContext.getBean(classOf[SelectorConsumer])
    await().atMost(20, SECONDS).until { () =>
      consumer.messageBodiesTrue == java.util.List.of("test1", "test2") &&
        consumer.messageBodiesFalse == java.util.List.of("test3")
    }

  @Test
  def testTopic(): Unit =
    val producer = applicationContext.getBean(classOf[SelectorProducer])
    producer.sendTopic("test1", false)
    producer.sendTopic("test2", true)

    val consumer = applicationContext.getBean(classOf[SelectorConsumer])
    await().atMost(20, SECONDS).until(() => consumer.messageBodiesTopic == java.util.List.of("test2"))

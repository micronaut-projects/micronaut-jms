package io.micronaut.jms.docs.delivery

import io.micronaut.jms.docs.AbstractJmsSpec
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test

import java.util.concurrent.TimeUnit.SECONDS
import scala.jdk.CollectionConverters.*

class DeliverySpec extends AbstractJmsSpec:

  @Test
  def testDeliveryModeAndPriority(): Unit =
    val producer = applicationContext.getBean(classOf[AlertProducer])
    producer.send("disk full")
    producer.sendWithPriority("cpu hot", 9)

    val listener = applicationContext.getBean(classOf[AlertListener])
    val expected = Set("disk full 7 NON_PERSISTENT", "cpu hot 9 NON_PERSISTENT")
    await().atMost(20, SECONDS).until(() => listener.received.asScala.toSet == expected)

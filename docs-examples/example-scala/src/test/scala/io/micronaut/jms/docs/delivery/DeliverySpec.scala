package io.micronaut.jms.docs.delivery

import io.micronaut.jms.docs.AbstractJmsSpec
import jakarta.jms.DeliveryMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DeliverySpec extends AbstractJmsSpec:

  @Test
  def testDeliveryModeAndPriority(): Unit =
    val producer = applicationContext.getBean(classOf[AlertProducer])
    producer.send("disk full")
    producer.sendWithPriority("cpu hot", 9)

    val alerts = receive("alerts", 2) { message =>
      (message.getBody(classOf[String]), message.getJMSPriority, message.getJMSDeliveryMode)
    }
    assertEquals(
      Set(("disk full", 7, DeliveryMode.NON_PERSISTENT), ("cpu hot", 9, DeliveryMode.NON_PERSISTENT)),
      alerts.toSet
    )

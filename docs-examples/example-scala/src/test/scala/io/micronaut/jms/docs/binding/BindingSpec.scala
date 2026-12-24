package io.micronaut.jms.docs.binding

import io.micronaut.jms.docs.AbstractJmsSpec
import io.micronaut.jms.model.JMSHeaders.JMS_CORRELATION_ID
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import java.util.concurrent.TimeUnit.SECONDS
import scala.jdk.CollectionConverters.*

class BindingSpec extends AbstractJmsSpec:

  @Test
  def testMapProducerAndConsumerWithHeaders(): Unit =
    val body = Map[String, java.io.Serializable]("foo" -> Int.box(123), "bar" -> Boolean.box(true)).asJava
    applicationContext.getBean(classOf[MapProducer])
      .send(body, "correlation", "string", true, 1.toByte, 2.toShort, 3, 4L, 5.5f, 6.5)

    val mapConsumer = applicationContext.getBean(classOf[MapConsumer])
    await().atMost(20, SECONDS).until(() => mapConsumer.messages.size == 1)

    assertEquals(body, mapConsumer.messageBodies.get(0))
    val expected = Map[String, Any](
      JMS_CORRELATION_ID -> "correlation",
      "CustomStringHeader" -> "string",
      "CustomBooleanHeader" -> true,
      "CustomByteHeader" -> 1.toByte,
      "CustomShortHeader" -> 2.toShort,
      "CustomIntegerHeader" -> 3,
      "CustomLongHeader" -> 4L,
      "CustomFloatHeader" -> 5.5f,
      "CustomDoubleHeader" -> 6.5
    )
    assertEquals(expected, mapConsumer.messageHeaders.get(0).filter((name, _) => expected.contains(name)))

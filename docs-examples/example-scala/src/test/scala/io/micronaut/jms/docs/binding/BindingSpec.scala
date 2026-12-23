package io.micronaut.jms.docs.binding

import io.micronaut.jms.docs.AbstractJmsSpec
import jakarta.jms.MapMessage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

import scala.jdk.CollectionConverters.*

class BindingSpec extends AbstractJmsSpec:

  @Test
  def testMapProducerWithHeaders(): Unit =
    val body = Map[String, java.io.Serializable]("foo" -> Int.box(123), "bar" -> Boolean.box(true)).asJava
    applicationContext.getBean(classOf[MapProducer])
      .send(body, "correlation", "string", true, 1.toByte, 2.toShort, 3, 4L, 5.5f, 6.5)

    receive("queue_map", 1) { message =>
      val received = message.asInstanceOf[MapMessage]
      assertEquals(123, received.getInt("foo"))
      assertEquals(true, received.getBoolean("bar"))
      assertEquals("correlation", message.getJMSCorrelationID)
      assertEquals("string", message.getStringProperty("CustomStringHeader"))
      assertEquals(true, message.getObjectProperty("CustomBooleanHeader"))
      assertEquals(1.toByte, message.getObjectProperty("CustomByteHeader"))
      assertEquals(2.toShort, message.getObjectProperty("CustomShortHeader"))
      assertEquals(3, message.getObjectProperty("CustomIntegerHeader"))
      assertEquals(4L, message.getObjectProperty("CustomLongHeader"))
      assertEquals(5.5f, message.getObjectProperty("CustomFloatHeader"))
      assertEquals(6.5, message.getObjectProperty("CustomDoubleHeader"))
    }

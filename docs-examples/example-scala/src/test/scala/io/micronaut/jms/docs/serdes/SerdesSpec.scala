package io.micronaut.jms.docs.serdes

import io.micronaut.jms.docs.AbstractJmsSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SerdesSpec extends AbstractJmsSpec:

  @Test
  def theSerializerOfTheDestinationIsUsed(): Unit =
    applicationContext.getBean(classOf[TagProducer]).send(List("jms", "oracle"))

    val serdes = applicationContext.getBean(classOf[CsvSerdes])
    val messages = receive("tags", 1) { message =>
      (message.getBody(classOf[String]), serdes.deserialize(message, classOf[List[String]]))
    }
    assertEquals(Seq(("jms,oracle", List("jms", "oracle"))), messages)

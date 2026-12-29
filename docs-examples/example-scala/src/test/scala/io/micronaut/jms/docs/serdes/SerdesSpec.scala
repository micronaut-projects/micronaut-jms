package io.micronaut.jms.docs.serdes

import io.micronaut.jms.docs.AbstractJmsSpec
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test

import java.util.concurrent.TimeUnit.SECONDS

class SerdesSpec extends AbstractJmsSpec:

  @Test
  def theSerializerAndDeserializerOfTheDestinationAreUsed(): Unit =
    applicationContext.getBean(classOf[TagProducer]).send(List("jms", "oracle"))

    val listener = applicationContext.getBean(classOf[TagListener])
    await().atMost(20, SECONDS).until(() => listener.received == java.util.List.of(List("jms", "oracle")))

package io.micronaut.jms.docs.quickstart

import io.micronaut.jms.docs.AbstractJmsSpec
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test

import java.util.concurrent.TimeUnit.SECONDS

class QuickstartSpec extends AbstractJmsSpec:

  @Test
  def testTextProducerAndConsumer(): Unit =
    // tag::producer[]
    val textProducer = applicationContext.getBean(classOf[TextProducer])
    textProducer.send("quickstart")
    // end::producer[]

    val textConsumer = applicationContext.getBean(classOf[TextConsumer])
    await().atMost(20, SECONDS).until(() => textConsumer.messages == java.util.List.of("quickstart"))

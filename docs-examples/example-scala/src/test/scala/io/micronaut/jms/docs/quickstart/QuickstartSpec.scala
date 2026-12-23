package io.micronaut.jms.docs.quickstart

import io.micronaut.jms.docs.AbstractJmsSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class QuickstartSpec extends AbstractJmsSpec:

  @Test
  def testTextProducer(): Unit =
    // tag::producer[]
    val textProducer = applicationContext.getBean(classOf[TextProducer])
    textProducer.send("quickstart")
    // end::producer[]

    assertEquals(Seq("quickstart"), receive("queue_text", 1)(_.getBody(classOf[String])))

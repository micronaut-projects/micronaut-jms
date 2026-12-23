package io.micronaut.jms.docs.concurrency

import io.micronaut.jms.docs.AbstractJmsSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ConcurrencySpec extends AbstractJmsSpec:

  @Test
  def testTransactedSendIsCommitted(): Unit =
    applicationContext.getBean(classOf[JobProducer]).submit("job-1")

    assertEquals(Seq("job-1"), receive("jobs", 1)(_.getBody(classOf[String])))

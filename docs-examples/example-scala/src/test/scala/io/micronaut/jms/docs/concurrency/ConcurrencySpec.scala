package io.micronaut.jms.docs.concurrency

import io.micronaut.jms.docs.AbstractJmsSpec
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test

import java.util.concurrent.TimeUnit.SECONDS

class ConcurrencySpec extends AbstractJmsSpec:

  @Test
  def testJobsAreHandledByThreeConsumers(): Unit =
    val producer = applicationContext.getBean(classOf[JobProducer])
    for i <- 1 to 30 do producer.submit(s"job-$i")

    val listener = applicationContext.getBean(classOf[JobListener])
    await().atMost(20, SECONDS).until(() => listener.processed.get == 30 && listener.sessions.size > 1)

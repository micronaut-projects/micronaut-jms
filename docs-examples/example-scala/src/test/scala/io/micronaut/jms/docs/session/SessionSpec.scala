package io.micronaut.jms.docs.session

import io.micronaut.jms.docs.AbstractJmsSpec
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test

import java.util.concurrent.TimeUnit.SECONDS

class SessionSpec extends AbstractJmsSpec:

  @Test
  def testReplyOnTheListenerSession(): Unit =
    applicationContext.getBean(classOf[OrderProducer]).send("A1")

    val listener = applicationContext.getBean(classOf[OrderListener])
    await().atMost(20, SECONDS).until(() => listener.confirmations == java.util.List.of("confirmed A1"))

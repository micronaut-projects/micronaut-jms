package io.micronaut.jms.docs.subscription

import io.micronaut.jms.docs.AbstractJmsSpec
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test

import java.util.concurrent.TimeUnit.SECONDS

class DurableSubscriptionSpec extends AbstractJmsSpec:

  @Test
  def durableSubscriberReceivesPublishedMessages(): Unit =
    val publisher = applicationContext.getBean(classOf[OrderPublisher])
    val listener = applicationContext.getBean(classOf[AuditListener])
    publisher.publish("order-1")
    publisher.publish("order-2")

    await().atMost(20, SECONDS).until(() => listener.audited == java.util.List.of("order-1", "order-2"))

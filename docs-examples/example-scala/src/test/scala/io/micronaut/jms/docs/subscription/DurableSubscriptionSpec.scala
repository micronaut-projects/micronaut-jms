package io.micronaut.jms.docs.subscription

import io.micronaut.context.ApplicationContext
import io.micronaut.jms.docs.AbstractJmsSpec
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Test

import java.util.concurrent.TimeUnit.SECONDS
import scala.jdk.CollectionConverters.*
import scala.util.Using

class DurableSubscriptionSpec extends AbstractJmsSpec:

  // One broker for all applications of the test
  override protected val configuration: Map[String, Object] = super.configuration

  @Test
  def durableSubscriberReceivesMessagesPublishedWhileDisconnected(): Unit =
    // This application has no listener. Its connection keeps the broker running
    val publisher = applicationContext.getBean(classOf[OrderPublisher])
    publisher.publish("before the subscription")

    withAuditListener { listener =>
      publisher.publish("order-1")
      awaitOrders(listener, "order-1")
    }

    publisher.publish("order-2")

    withAuditListener { listener =>
      awaitOrders(listener, "order-2")
    }

  private def withAuditListener(test: AuditListener => Unit): Unit =
    val auditConfiguration = configuration + ("audit.enabled" -> "true")
    Using.resource(ApplicationContext.run(auditConfiguration.asJava, "test")) { context =>
      test(context.getBean(classOf[AuditListener]))
    }

  private def awaitOrders(listener: AuditListener, orders: String*): Unit =
    await().atMost(20, SECONDS).until(() => listener.audited.asScala.toSeq == orders)

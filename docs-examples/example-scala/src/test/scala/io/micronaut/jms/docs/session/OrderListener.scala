package io.micronaut.jms.docs.session

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.annotations.{JMSListener, Queue}
import io.micronaut.messaging.annotation.MessageBody
import jakarta.jms.Session

import java.util.concurrent.CopyOnWriteArrayList
import scala.util.Using
// end::imports[]

@Requires(property = "spec.name", value = "SessionSpec")
// tag::clazz[]
@JMSListener(CONNECTION_FACTORY_BEAN_NAME)
class OrderListener:

  val confirmations = CopyOnWriteArrayList[String]()

  @Queue(value = "orders", transacted = true)
  def receive(@MessageBody order: String, session: Session): Unit = // <1>
    Using.resource(session.createProducer(session.createQueue("order_confirmations"))) { producer => // <2>
      producer.send(session.createTextMessage(s"confirmed $order"))
    }

  @Queue("order_confirmations")
  def confirmed(@MessageBody confirmation: String): Unit =
    confirmations.add(confirmation)
// end::clazz[]

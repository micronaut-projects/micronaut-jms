package io.micronaut.jms.docs.configuration

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.context.event.{BeanCreatedEvent, BeanCreatedEventListener}
import jakarta.inject.Singleton
import jakarta.jms.ConnectionFactory
import org.apache.activemq.ActiveMQConnectionFactory
// end::imports[]

@Requires(property = "spec.name", value = "CustomizeBrokerSpec")
// tag::clazz[]
@Singleton
class CustomizeBrokerJMSConnectionPoolListener extends BeanCreatedEventListener[ConnectionFactory]:

  override def onCreated(event: BeanCreatedEvent[ConnectionFactory]): ConnectionFactory =
    event.getBean match
      case activeMq: ActiveMQConnectionFactory =>
        activeMq.setUseAsyncSend(true)
        activeMq
      case other => other
// end::clazz[]

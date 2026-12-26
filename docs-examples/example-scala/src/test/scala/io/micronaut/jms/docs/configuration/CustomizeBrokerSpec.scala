package io.micronaut.jms.docs.configuration

import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.jms.activemq.classic.configuration.ActiveMqClassicConfiguration.CONNECTION_FACTORY_BEAN_NAME
import io.micronaut.jms.docs.AbstractJmsSpec
import org.apache.activemq.ActiveMQConnectionFactory
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CustomizeBrokerSpec extends AbstractJmsSpec:

  @Test
  def testCustomizeBroker(): Unit =
    val connectionFactory = applicationContext.getBean(
      classOf[ActiveMQConnectionFactory], Qualifiers.byName(CONNECTION_FACTORY_BEAN_NAME))

    assertTrue(connectionFactory.isUseAsyncSend)

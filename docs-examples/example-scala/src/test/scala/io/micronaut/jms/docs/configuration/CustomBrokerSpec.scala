package io.micronaut.jms.docs.configuration

import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.jms.docs.AbstractJmsSpec
import io.micronaut.jms.pool.{JMSConnectionPool, PooledConnection}
import jakarta.jms.XAConnection
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class CustomBrokerSpec extends AbstractJmsSpec:

  @Test
  def testCustomBroker(): Unit =
    val connectionPool = applicationContext.getBean(
      classOf[JMSConnectionPool], Qualifiers.byName("activeMQXAConnectionFactory"))

    val connection = assertInstanceOf(classOf[PooledConnection], connectionPool.createConnection())
    assertInstanceOf(classOf[XAConnection], connection.get)

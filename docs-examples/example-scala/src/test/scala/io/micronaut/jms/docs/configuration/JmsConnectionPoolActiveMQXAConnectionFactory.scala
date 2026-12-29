package io.micronaut.jms.docs.configuration

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.context.annotation.{EachBean, Factory, Primary}
import io.micronaut.jms.configuration.properties.JMSConfigurationProperties
import io.micronaut.jms.pool.JMSConnectionPool
import jakarta.inject.Singleton
import org.apache.activemq.ActiveMQXAConnectionFactory
// end::imports[]

@Requires(property = "spec.name", value = "CustomBrokerSpec")
// tag::clazz[]
@Factory
class JmsConnectionPoolActiveMQXAConnectionFactory(properties: JMSConfigurationProperties):

  @EachBean(classOf[ActiveMQXAConnectionFactory])
  @Singleton
  @Primary
  def createJmsConnectionPool(connectionFactory: ActiveMQXAConnectionFactory): JMSConnectionPool =
    JMSConnectionPool(connectionFactory, properties.getInitialPoolSize, properties.getMaxPoolSize)
// end::clazz[]

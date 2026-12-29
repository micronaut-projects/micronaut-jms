package io.micronaut.jms.docs.serdes

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.jms.serdes.{Deserializer, Serializer}
import io.micronaut.messaging.exceptions.MessagingException
import jakarta.inject.{Named, Singleton}
import jakarta.jms.{JMSException, Message, Session, TextMessage}
// end::imports[]

@Requires(property = "spec.name", value = "SerdesSpec")
// tag::clazz[]
@Singleton
@Named("csv") // <1>
class CsvSerdes extends Serializer, Deserializer:

  override def serialize(session: Session, body: Object): Message =
    try session.createTextMessage(body.asInstanceOf[List[String]].mkString(","))
    catch case e: JMSException => throw MessagingException("Unable to create the message", e)

  override def deserialize[T](message: Message, `type`: Class[T]): T =
    try `type`.cast(message.asInstanceOf[TextMessage].getText.split(',').toList)
    catch case e: JMSException => throw MessagingException("Unable to read the message", e)
// end::clazz[]

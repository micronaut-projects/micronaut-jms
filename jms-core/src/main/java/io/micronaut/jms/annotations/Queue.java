/*
 * Copyright 2017-2020 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.jms.annotations;

import io.micronaut.context.annotation.AliasFor;
import io.micronaut.context.annotation.Executable;
import io.micronaut.jms.listener.JMSListenerErrorHandler;
import io.micronaut.jms.listener.JMSListenerSuccessHandler;
import io.micronaut.jms.model.JMSDeliveryMode;
import io.micronaut.messaging.annotation.MessageMapping;

import jakarta.jms.Message;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.Target;

import static jakarta.jms.Session.AUTO_ACKNOWLEDGE;
import static java.lang.annotation.ElementType.METHOD;
import static java.lang.annotation.RetentionPolicy.RUNTIME;

/**
 * Binds a {@link jakarta.jms.Queue} to a method for receiving or sending a {@link jakarta.jms.Message}.
 * <p>
 * Usage:
 * <pre>
 * &#64;JMSListener("myConnectionFactory")
 * public class Listener {
 *      &#64;Queue("my-queue")
 *      public &lt;T&gt; void handle(@MessageBody T body, @MessageHeader(JMSHeaders.JMS_MESSAGE_ID) String messageID) {
 *          // do some logic with body and messageID
 *      }
 *
 *      &#64;Queue(
 *          value = "my-queue-2",
 *          consumers = 5,
 *          transacted = true
 *      )
 *      public &lt;T&gt; void handleConcurrently(@MessageBody T body, @MessageHeader("X-Arbitrary-Header") String arbitraryHeader) {
 *          // do some logic with body and arbitraryHeader
 *      }
 * }
 * </pre>
 *
 * @author Elliott Pope
 * @since 1.0.0
 */
@Documented
@Retention(RUNTIME)
@Target(METHOD)
@Executable(processOnStartup = true)
@MessageMapping
public @interface Queue {

    /**
     * The name of the queue to target.
     * @return the name
     */
    @AliasFor(annotation = MessageMapping.class, member = "value")
    String value();

    /**
     * The name of a {@link io.micronaut.jms.serdes.Serializer} in the bean
     * context to use to serialize an object into a {@link jakarta.jms.Message}
     * when sending. If not specified, defaults to
     * {@link io.micronaut.jms.serdes.DefaultSerializerDeserializer}.
     *
     * @return the serializer bean name
     */
    String serializer() default "";

    /**
     * @return the acknowledge mode for the {@link io.micronaut.jms.listener.JMSListener}.
     * @see jakarta.jms.Session
     */
    int acknowledgeMode() default AUTO_ACKNOWLEDGE;

    /**
     * Whether the session is transacted. The broker must support transacted sessions.
     * <p>
     * On a listener, message receipt is transacted: the session is committed once the method returns and rolled
     * back if it fails. If the method returns a {@link java.util.concurrent.CompletionStage}, this happens once the
     * stage is complete. On a producer method, each message is sent on a transacted session of its own, committed
     * after the send. That transaction is the producer's own: a producer method called from a transacted listener
     * does not join the listener's transaction, so its message is committed even if the listener's transaction is
     * rolled back. To send in the listener's transaction, send with the listener's {@link jakarta.jms.Session}.
     *
     * @return true if transacted
     * @see jakarta.jms.Session
     */
    boolean transacted() default false;

    /**
     * @return the message selector for the queue
     */
    String messageSelector() default "";

    /**
     * The number of consumers of the listener method, each with its own session, so that messages are handled
     * concurrently. The consumers share one connection. The listener bean is a single instance whose method is
     * then called on several threads at once, so it must be thread-safe, and messages are no longer processed in
     * the order they were sent. Ignored by producers.
     *
     * @return the number of consumers
     * @since 5.2.0
     */
    int consumers() default 1;

    /**
     * The delivery mode of the messages that a producer method sends. Ignored by listeners. A
     * {@link io.micronaut.jms.annotations.MessageDeliveryMode} argument overrides it.
     *
     * @return the delivery mode
     * @since 5.2.0
     */
    JMSDeliveryMode deliveryMode() default JMSDeliveryMode.PERSISTENT;

    /**
     * The priority, from 0 (lowest) to 9, of the messages that a producer method sends. Ignored by listeners. A
     * {@link io.micronaut.jms.annotations.MessagePriority} argument overrides it.
     *
     * @return the priority
     * @since 5.2.0
     */
    int priority() default Message.DEFAULT_PRIORITY;

    /**
     * The name of a {@link io.micronaut.jms.serdes.Deserializer} in the bean
     * context that a listener method uses to convert each {@link jakarta.jms.Message} of the queue
     * into its {@code @MessageBody} argument. If not specified, defaults to
     * {@link io.micronaut.jms.serdes.DefaultSerializerDeserializer}.
     *
     * @return the deserializer bean name
     * @since 5.2.0
     */
    String deserializer() default "";

    /**
     * The success handlers to be injected into the message handling logic.
     * @return the classes of the success handlers to be added. These handlers must be present as {@link jakarta.inject.Singleton}
     *  instances.
     *
     * @since 3.0.0
     */
    Class<? extends JMSListenerSuccessHandler>[] successHandlers() default {};

    /**
     * The error handlers to be injected into the message handling logic.
     * @return the classes of the error handlers to be added. These handlers must be present as {@link jakarta.inject.Singleton}
     *  instances.
     *
     *  @since 3.0.0
     */
    Class<? extends JMSListenerErrorHandler>[] errorHandlers() default {};
}

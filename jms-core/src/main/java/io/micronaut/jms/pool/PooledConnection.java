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
package io.micronaut.jms.pool;

import jakarta.jms.Connection;
import jakarta.jms.ConnectionConsumer;
import jakarta.jms.ConnectionMetaData;
import jakarta.jms.Destination;
import jakarta.jms.ExceptionListener;
import jakarta.jms.JMSException;
import jakarta.jms.ServerSessionPool;
import jakarta.jms.Session;
import jakarta.jms.Topic;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Wrapper for {@link Connection} that returns it to the
 * {@link JMSConnectionPool} with a call to {@link AutoCloseable#close()}.
 *
 * @author Elliott Pope
 * @see AutoCloseable
 * @see JMSConnectionPool
 * @since 1.0.0
 */
public class PooledConnection extends PooledObject<Connection> implements Connection {

    private final AtomicReference<JMSException> failure = new AtomicReference<>();
    private final AtomicReference<ExceptionListener> exceptionListener = new AtomicReference<>();
    private final AtomicReference<ExceptionListener> providerExceptionListener = new AtomicReference<>();

    public PooledConnection(Connection connection,
                            AbstractPool<PooledObject<Connection>> connectionPool) {
        super(connectionPool, connection);
    }

    public static PooledConnection of(PooledObject<Connection> pooledObject) {
        return (PooledConnection) pooledObject;
    }

    @Override
    public Session createSession(boolean transacted,
                                 int acknowledgeMode) throws JMSException {
        return get().createSession(transacted, acknowledgeMode);
    }

    @Override
    public Session createSession(int sessionMode) throws JMSException {
        return get().createSession(sessionMode);
    }

    @Override
    public Session createSession() throws JMSException {
        return get().createSession();
    }

    @Override
    public String getClientID() throws JMSException {
        return get().getClientID();
    }

    @Override
    public void setClientID(String clientID) throws JMSException {
        get().setClientID(clientID);
    }

    @Override
    public ConnectionMetaData getMetaData() throws JMSException {
        return get().getMetaData();
    }

    @Override
    public ExceptionListener getExceptionListener() throws JMSException {
        return exceptionListener.get();
    }

    @Override
    public void setExceptionListener(ExceptionListener listener) throws JMSException {
        // the pool listens for the failures of the connection, and forwards them to this listener
        exceptionListener.set(listener);
    }

    /**
     * @return whether the JMS provider reported an error on the connection, so it is no longer used
     * @since 5.2.0
     */
    public boolean isBroken() {
        return failure.get() != null;
    }

    /**
     * Sets the exception listener that the connection factory of the provider had set on the connection, which
     * {@link #restoreProviderExceptionListener()} puts back.
     *
     * @param listener the listener of the provider, or {@code null}
     */
    void setProviderExceptionListener(ExceptionListener listener) {
        providerExceptionListener.set(listener);
        exceptionListener.set(listener);
    }

    /**
     * Marks the connection as broken because its pool closed it, so that the pool discards it rather than lend it
     * again, without telling an exception listener.
     */
    void markClosedByPool() {
        failure.compareAndSet(null, new JMSException("The JMS connection pool closed the connection"));
    }

    /**
     * Replaces the exception listener that a borrower set by the one the connection factory of the provider had set.
     */
    void restoreProviderExceptionListener() {
        exceptionListener.set(providerExceptionListener.get());
    }

    /**
     * @return the first error that the JMS provider reported on the connection, or {@code null}
     */
    JMSException getFailure() {
        return failure.get();
    }

    /**
     * Marks the connection as broken and forwards the error to the exception listener of the application, or to the
     * one the connection factory of the provider had set.
     *
     * @param exception the error that the JMS provider reported
     * @since 5.2.0
     */
    void onException(JMSException exception) {
        failure.compareAndSet(null, exception);
        ExceptionListener listener = exceptionListener.get();
        if (listener != null) {
            listener.onException(exception);
        }
    }

    @Override
    public void start() throws JMSException {
        get().start();
    }

    @Override
    public void stop() throws JMSException {
        get().stop();
    }

    @Override
    public ConnectionConsumer createConnectionConsumer(Destination destination,
                                                       String messageSelector,
                                                       ServerSessionPool sessionPool,
                                                       int maxMessages) throws JMSException {
        return get().createConnectionConsumer(destination, messageSelector, sessionPool, maxMessages);
    }

    @Override
    public ConnectionConsumer createSharedConnectionConsumer(Topic topic,
                                                             String subscriptionName,
                                                             String messageSelector,
                                                             ServerSessionPool sessionPool,
                                                             int maxMessages) throws JMSException {
        return get().createSharedConnectionConsumer(topic, subscriptionName, messageSelector, sessionPool, maxMessages);
    }

    @Override
    public ConnectionConsumer createDurableConnectionConsumer(Topic topic,
                                                              String subscriptionName,
                                                              String messageSelector,
                                                              ServerSessionPool sessionPool,
                                                              int maxMessages) throws JMSException {
        return get().createDurableConnectionConsumer(topic, subscriptionName, messageSelector, sessionPool, maxMessages);
    }

    @Override
    public ConnectionConsumer createSharedDurableConnectionConsumer(Topic topic,
                                                                    String subscriptionName,
                                                                    String messageSelector,
                                                                    ServerSessionPool sessionPool,
                                                                    int maxMessages) throws JMSException {
        return get().createSharedDurableConnectionConsumer(topic, subscriptionName, messageSelector, sessionPool, maxMessages);
    }

    @Override
    public String toString() {
        return "PooledConnection{Connection=" + get() + '}';
    }
}

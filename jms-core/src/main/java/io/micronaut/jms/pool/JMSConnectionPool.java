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

import io.micronaut.core.annotation.Internal;
import io.micronaut.messaging.exceptions.MessagingSystemException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.JMSContext;
import jakarta.jms.JMSException;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Decorator of the provided {@link ConnectionFactory} to ensure maximum reuse
 * of {@link Connection} instances.
 *
 * @author Elliott Pope
 * @since 1.0.0
 */
public class JMSConnectionPool extends AbstractPool<PooledObject<Connection>> implements ConnectionFactory {

    private static final Logger LOGGER = LoggerFactory.getLogger(JMSConnectionPool.class);

    private final ConnectionFactory connectionFactory;
    /**
     * The connections this pool opened and has not discarded, idle or lent, for {@link #close()}.
     */
    private final Set<PooledConnection> opened = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;

    public JMSConnectionPool(ConnectionFactory connectionFactory,
                             int initialPoolSize,
                             int maxPoolSize) {
        super(initialPoolSize, maxPoolSize);
        this.connectionFactory = connectionFactory;
        for (int i = 0; i < initialPoolSize; i++) {
            CompletableFuture.runAsync(() -> pool.add(create()));
        }
    }

    private PooledConnection doCreate() {
        if (closed) {
            throw new MessagingSystemException("The JMS connection pool is closed");
        }
        try {
            Connection connection = connectionFactory.createConnection();
            PooledConnection pooled = new PooledConnection(connection, this);
            listenForFailures(connection, pooled);
            connection.start(); // TODO config autostart
            opened.add(pooled);
            if (closed) {
                // created while or after the pool closed, whose close may not have seen it
                opened.remove(pooled);
                connection.close();
                throw new MessagingSystemException("The JMS connection pool is closed");
            }
            return pooled;
        } catch (JMSException | RuntimeException e) {
            throw new MessagingSystemException("Problem creating pooled Connection", e);
        }
    }

    private static void listenForFailures(Connection connection, PooledConnection pooled) {
        try {
            // keeps a listener that the provider already set, such as the one of ActiveMQConnectionFactory#setExceptionListener
            pooled.setProviderExceptionListener(connection.getExceptionListener());
            connection.setExceptionListener(pooled::onException);
        } catch (JMSException | RuntimeException e) {
            LOGGER.debug("The JMS provider does not report connection failures: {}", e.getMessage());
        }
    }

    @Override
    protected PooledConnection create(Object... args) {
        return doCreate();
    }

    private void doReset(PooledConnection pooledConnection) {
        // TODO
    }

    @Override
    protected void reset(PooledObject<Connection> pooledObject) {
        doReset(PooledConnection.of(pooledObject));
    }

    @Override
    protected boolean isValid(PooledObject<Connection> pooledObject) {
        return !PooledConnection.of(pooledObject).isBroken();
    }

    @Override
    protected void discard(PooledObject<Connection> pooledObject) {
        if (!opened.remove(PooledConnection.of(pooledObject)) && closed) {
            // closed with the pool already
            return;
        }
        LOGGER.warn("Closing a JMS connection that the provider reported an error on: {}", pooledObject.get(),
            PooledConnection.of(pooledObject).getFailure());
        try {
            pooledObject.get().close();
        } catch (JMSException | RuntimeException e) {
            LOGGER.debug("Unable to close a failed JMS connection: {}", e.getMessage(), e);
        }
    }

    @Override
    public Connection createConnection() throws JMSException {
        return PooledConnection.of(request());
    }

    @Override
    public Connection createConnection(String userName,
                                       String password) throws JMSException {
        throw new UnsupportedOperationException("Cannot request a Connection with credentials. " +
            "All credentials must be configured in the ConnectionFactory");
    }

    @Override
    public JMSContext createContext() {
        return connectionFactory.createContext();
    }

    @Override
    public JMSContext createContext(String userName,
                                    String password) {
        return connectionFactory.createContext(userName, password);
    }

    @Override
    public JMSContext createContext(String userName,
                                    String password,
                                    int sessionMode) {
        return connectionFactory.createContext(userName, password, sessionMode);
    }

    @Override
    public JMSContext createContext(int sessionMode) {
        return connectionFactory.createContext(sessionMode);
    }

    /**
     * Closes the connections this pool opened, the idle ones and those it lent, which closes the sessions on them.
     * It is meant for a pool that nothing uses any more, such as one destroyed with its context. A provider whose
     * connection factory does not close the connections it created when it is closed needs this, so that they do not
     * outlive the pool. The pool lends no connection afterwards, and opens none: one requested from it fails, and a
     * connection lent before and given back afterwards is discarded.
     *
     * @since 5.3.0
     */
    public void close() {
        closed = true;
        pool.clear();
        for (PooledConnection connection : opened) {
            opened.remove(connection);
            // broken, so that the pool discards it rather than lend it again when it is given back
            connection.markClosedByPool();
            try {
                connection.get().close();
            } catch (JMSException | RuntimeException e) {
                LOGGER.debug("Unable to close a pooled JMS connection: {}", e.getMessage(), e);
            }
        }
    }

    /**
     * Puts back, on every connection this pool opened, the exception listener that the connection factory of the
     * provider had set, in place of one that a borrower set and left. In development mode a pool that survives a
     * restart does this as the next application context adopts it, so that it no longer calls a listener of the
     * stopped application.
     *
     * @since 5.3.0
     */
    @Internal
    public void restoreProviderExceptionListeners() {
        for (PooledConnection connection : opened) {
            connection.restoreProviderExceptionListener();
        }
    }

    /**
     * Provides access to the underlying {@link ConnectionFactory}.
     *
     * @return the connection factory
     */
    public ConnectionFactory getConnectionFactory() {
        return connectionFactory;
    }

    @Override
    public String toString() {
        return "JMSConnectionPool{" +
            "initialSize=" + initialSize +
            ", maxSize=" + maxSize +
            ", connectionFactory=" + connectionFactory +
            '}';
    }
}

/*
 * Copyright 2017-2022 original authors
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
package io.micronaut.jms.listener;

import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.jms.configuration.properties.JMSListenerRecoveryConfiguration;
import io.micronaut.jms.model.JMSDestinationType;
import io.micronaut.jms.observation.JMSMessageObserver;
import io.micronaut.jms.pool.JMSConnectionPool;
import io.micronaut.jms.pool.PooledObject;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import jakarta.jms.Connection;
import jakarta.jms.ExceptionListener;
import jakarta.jms.JMSException;
import jakarta.jms.MessageListener;
import jakarta.jms.Session;
import java.util.ArrayList;
import java.util.Collection;
import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/**
 * Registry for all {@link JMSListener}s managed by Micronaut JMS. Listeners can be dynamically registered
 *  using the {@link JMSListenerRegistry#register(Connection, JMSDestinationType, String, boolean, int, MessageListener, ExecutorService, boolean, Optional)}
 *  method. When the application context closes, all open connections, listeners, and sessions, are closed.
 *
 * <p>The registry listens for the errors that the JMS provider reports on the connections of the listeners it creates.
 * After an error, each listener of the connection checks its session, and one whose session no longer works closes
 * its session and consumer and creates them again on the same connection, retrying with a growing delay as
 * {@link JMSListenerRecoveryConfiguration configured} until it succeeds or the listener shuts down.</p>
 *
 * @author Elliott Pope
 * @since 2.1.1
 */
@Singleton
public class JMSListenerRegistry {

    /**
     * The {@link JMSListenerRecoveryConfiguration} defaults, for a registry created without a configuration.
     */
    static final JMSListenerRecoveryConfiguration DEFAULT_RECOVERY = new JMSListenerRecoveryConfiguration() {
        @Override
        public boolean isEnabled() {
            return JMSListenerRecoveryConfiguration.DEFAULT_ENABLED;
        }

        @Override
        public int getWarnAttempts() {
            return JMSListenerRecoveryConfiguration.DEFAULT_WARN_ATTEMPTS;
        }

        @Override
        public Duration getInitialDelay() {
            return Duration.parse(JMSListenerRecoveryConfiguration.DEFAULT_INITIAL_DELAY);
        }

        @Override
        public Duration getMaxDelay() {
            return Duration.parse(JMSListenerRecoveryConfiguration.DEFAULT_MAX_DELAY);
        }
    };

    private static final Logger LOGGER = LoggerFactory.getLogger(JMSListenerRegistry.class);
    private final Set<JMSListener> listeners = Collections.synchronizedSet(new HashSet<>());
    private final Map<JMSListener, PooledObject<?>> pooledConnections = Collections.synchronizedMap(new IdentityHashMap<>());
    private final Map<JMSListener, Connection> dedicatedConnections = Collections.synchronizedMap(new IdentityHashMap<>());
    private final Collection<GlobalJMSListenerSuccessHandler> globalSuccessHandlers;
    private final Collection<GlobalJMSListenerErrorHandler> globalErrorHandlers;
    private final Collection<JMSMessageObserver> observers;
    private final JMSListenerRecoveryConfiguration recoveryConfiguration;
    private final Map<Connection, ConnectionErrors> connectionErrors = Collections.synchronizedMap(new IdentityHashMap<>());
    private final Set<JMSListener> recovering = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    /**
     * The errors reported for listeners whose session was being checked, which check it again once the check ends:
     * guarded by {@link #recovering}.
     */
    private final Map<JMSListener, JMSException> reportedDuringCheck = new IdentityHashMap<>();
    private @Nullable ScheduledExecutorService recoveryExecutor;
    private boolean shutdown;

    /**
     * @param globalSuccessHandlers The success handlers of every listener
     * @param globalErrorHandlers   The error handlers of every listener
     * @deprecated Use {@link #JMSListenerRegistry(Collection, Collection, Collection, JMSListenerRecoveryConfiguration)} instead
     */
    @Deprecated(since = "5.2.0", forRemoval = true)
    public JMSListenerRegistry(
        Collection<GlobalJMSListenerSuccessHandler> globalSuccessHandlers,
        Collection<GlobalJMSListenerErrorHandler> globalErrorHandlers) {
        this(globalSuccessHandlers, globalErrorHandlers, List.of(), DEFAULT_RECOVERY);
    }

    /**
     * @param globalSuccessHandlers The success handlers of every listener
     * @param globalErrorHandlers   The error handlers of every listener
     * @param observers             The observers of the messages of every listener
     * @param recoveryConfiguration How listeners recover from a failed session
     * @throws ConfigurationException if a recovery delay isn't positive, the maximum delay is shorter than the
     *                                initial delay, or the number of warning attempts is less than 1
     * @since 5.2.0
     */
    @Inject
    public JMSListenerRegistry(
        Collection<GlobalJMSListenerSuccessHandler> globalSuccessHandlers,
        Collection<GlobalJMSListenerErrorHandler> globalErrorHandlers,
        Collection<JMSMessageObserver> observers,
        JMSListenerRecoveryConfiguration recoveryConfiguration) {
        this.globalSuccessHandlers = globalSuccessHandlers;
        this.globalErrorHandlers = globalErrorHandlers;
        this.observers = observers;
        this.recoveryConfiguration = validate(recoveryConfiguration);
    }

    private static JMSListenerRecoveryConfiguration validate(JMSListenerRecoveryConfiguration configuration) {
        String prefix = JMSListenerRecoveryConfiguration.PREFIX;
        Duration initialDelay = configuration.getInitialDelay();
        Duration maxDelay = configuration.getMaxDelay();
        // retries never stop, so a delay that isn't positive would retry back to back or overflow
        if (initialDelay == null || initialDelay.isNegative() || initialDelay.isZero()) {
            throw new ConfigurationException(prefix + ".initial-delay must be positive, but is " + initialDelay);
        }
        if (maxDelay == null || maxDelay.compareTo(initialDelay) < 0) {
            throw new ConfigurationException(prefix + ".max-delay must not be shorter than " + prefix
                + ".initial-delay (" + initialDelay + "), but is " + maxDelay);
        }
        if (configuration.getWarnAttempts() < 1) {
            throw new ConfigurationException(prefix + ".warn-attempts must be at least 1, but is " + configuration.getWarnAttempts());
        }
        return configuration;
    }

    /**
     * Registers a new listener to be managed by Micronaut JMS.
     *
     * @param listener - the listener to be registered
     * @param autoStart - whether the listener should be automatically started when registered
     * @throws JMSException - if the listener fails to start
     */
    public void register(JMSListener listener, boolean autoStart) throws JMSException {
        if (autoStart) {
            listener.start();
        }
        listeners.add(listener);
    }

    /**
     * Creates and registers a new listener to be managed by Micronaut JMS.
     *
     * @param connection - the {@link Connection} the listener will be linked to
     * @param destinationType - the {@link JMSDestinationType} of the target destination
     * @param destination - the name of the target destination
     * @param transacted - whether the listener should commit the transaction once the message is received
     * @param acknowledgeMode - whether the message receipt should be acknowledged
     * @param delegate - the underlying handler to delegate to
     * @param executor - the {@link ExecutorService} to perform the message handling logic on.
     * @param autoStart -  whether the listener should be automatically started when registered
     * @param messageSelector - the message selector for the listener
     * @return the listener that has been registered
     * @throws JMSException - if the listener fails to start
     */
    public JMSListener register(
            Connection connection,
            JMSDestinationType destinationType,
            String destination,
            final boolean transacted,
            final int acknowledgeMode,
            MessageListener delegate,
            ExecutorService executor,
            boolean autoStart,
            Optional<String> messageSelector) throws JMSException {
        return register(connection, destinationType, destination, transacted, acknowledgeMode, delegate, executor, autoStart, messageSelector, null);
    }

    /**
     * Creates and registers a new listener to be managed by Micronaut JMS, optionally with a named topic
     * subscription. When the subscription {@link JMSTopicSubscription#requiresDedicatedConnection() requires a
     * dedicated connection}, the given connection must not be pooled: the registry closes it when the
     * listener shuts down. If registration fails, the caller still owns the connection and must close it.
     *
     * @param connection - the {@link Connection} the listener will be linked to
     * @param destinationType - the {@link JMSDestinationType} of the target destination
     * @param destination - the name of the target destination
     * @param transacted - whether the listener should commit the transaction once the message is received
     * @param acknowledgeMode - whether the message receipt should be acknowledged
     * @param delegate - the underlying handler to delegate to
     * @param executor - the {@link ExecutorService} to perform the message handling logic on.
     * @param autoStart -  whether the listener should be automatically started when registered
     * @param messageSelector - the message selector for the listener
     * @param subscription - the named topic subscription, or {@code null}
     * @return the listener that has been registered
     * @throws JMSException - if the listener fails to start
     * @since 5.2.0
     */
    @SuppressWarnings("java:S107") // extends the existing register overload with the subscription
    public JMSListener register(
            Connection connection,
            JMSDestinationType destinationType,
            String destination,
            final boolean transacted,
            final int acknowledgeMode,
            MessageListener delegate,
            ExecutorService executor,
            boolean autoStart,
            Optional<String> messageSelector,
            @Nullable JMSTopicSubscription subscription) throws JMSException {
        connection.start();
        Session session = connection.createSession(transacted, acknowledgeMode);
        JMSListener listener;
        try {
            // the listener rejects some combinations, such as a subscription on a queue, which must close the session too
            listener = new JMSListener(session, delegate, destinationType, destination, executor, messageSelector, subscription);
            if (CollectionUtils.isNotEmpty(globalSuccessHandlers)) {
                listener.addSuccessHandlers(globalSuccessHandlers);
            }
            if (CollectionUtils.isNotEmpty(globalErrorHandlers)) {
                listener.addErrorHandlers(globalErrorHandlers);
            }
            if (CollectionUtils.isNotEmpty(observers)) {
                listener.addObservers(observers);
            }
            if (transacted) {
                listener.addSuccessHandlers(new TransactionalJMSListenerSuccessHandler());
                listener.addErrorHandlers(new TransactionalJMSListenerErrorHandler());
            }
            if (acknowledgeMode == Session.CLIENT_ACKNOWLEDGE) {
                listener.addSuccessHandlers(new AcknowledgingJMSListenerSuccessHandler());
            }
            listener.addErrorHandlers(new LoggingJMSListenerErrorHandler());
            this.register(listener, autoStart);
        } catch (JMSException | RuntimeException e) {
            try {
                session.close();
            } catch (JMSException | RuntimeException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
        if (subscription != null && subscription.requiresDedicatedConnection() && !(connection instanceof PooledObject<?>)) {
            // only once the listener has started: the caller closes the connection if registration fails
            dedicatedConnections.put(listener, connection);
        }
        if (connection instanceof PooledObject<?> pooled) {
            // returned to its pool once its listener stops, so that every re-registration, also against a pool that
            // outlives this registry in development mode, can lend it again
            pooledConnections.put(listener, pooled);
        }
        if (recoveryConfiguration.isEnabled()) {
            listener.setSessionFactory(() -> connection.createSession(transacted, acknowledgeMode));
            listenForErrors(connection, listener);
        }
        return listener;
    }

    /**
     * Adds the listener to those that check their session when the provider reports an error on the connection. The
     * first listener of a connection sets its exception listener, which still forwards the errors to the exception
     * listener that was set before.
     */
    private void listenForErrors(Connection connection, JMSListener listener) {
        ConnectionErrors errors;
        synchronized (connectionErrors) {
            errors = connectionErrors.get(connection);
            if (errors == null) {
                try {
                    errors = new ConnectionErrors(connection, connection.getExceptionListener());
                    connection.setExceptionListener(errors);
                } catch (JMSException | RuntimeException e) {
                    LOGGER.debug("The JMS provider does not report the errors of connection {}, so the listener of {} "
                        + "can't recover a failed session: {}", connection, listener, e.getMessage());
                    return;
                }
                connectionErrors.put(connection, errors);
            }
            errors.consumers.add(listener);
        }
    }

    /**
     * Removes the listener from those that check their session when the provider reports an error on the connection,
     * and gives the connection its previous exception listener back once it has no more listeners.
     */
    private void stopListeningForErrors(JMSListener listener) {
        forgetCheck(listener);
        synchronized (connectionErrors) {
            for (ConnectionErrors errors : connectionErrors.values()) {
                if (errors.consumers.remove(listener) && errors.consumers.isEmpty()) {
                    connectionErrors.remove(errors.connection);
                    errors.restore();
                    return;
                }
            }
        }
    }

    /**
     * Checks the session of the listener, unless a previous attempt already found it broken, and recreates it. A
     * failed attempt is retried after {@link #delay(int)}, without limit: the provider may not report another error,
     * since Oracle AQ, for example, only checks the sessions that are still open, so a listener that stopped retrying
     * would never receive messages again.
     *
     * @param listener the listener
     * @param error    the error that the provider reported
     * @param attempt  the attempt, from 1
     */
    void recover(JMSListener listener, JMSException error, int attempt) {
        if (!listeners.contains(listener)) {
            forgetCheck(listener);
            return;
        }
        if (attempt == 1) {
            if (!listener.isSessionBroken()) {
                // for example a rejected asynchronous send, which ActiveMQ reports on a connection that still works
                LOGGER.debug("The session of the listener of {} still works after the JMS provider reported: {}",
                    listener, error.getMessage());
                endCheck(listener);
                return;
            }
            if (LOGGER.isWarnEnabled()) {
                LOGGER.warn("The session of the listener of {} failed after the JMS provider reported: {}. Recreating it",
                    listener, describe(error));
            }
        }
        try {
            if (listener.recreateSession()) {
                LOGGER.info("Recreated the session of the listener of {} (attempt {})", listener, attempt);
            }
            endCheck(listener);
        } catch (JMSException | RuntimeException e) {
            Duration delay = delay(attempt);
            logFailedAttempt(listener, attempt, delay, e);
            schedule(() -> recover(listener, error, attempt + 1), delay, listener);
        }
    }

    private void logFailedAttempt(JMSListener listener, int attempt, Duration delay, Exception failure) {
        if (attempt <= recoveryConfiguration.getWarnAttempts()) {
            if (LOGGER.isWarnEnabled()) {
                LOGGER.warn("Unable to recreate the session of the listener of {} (attempt {}), retrying in {}: {}",
                    listener, attempt, delay, describe(failure));
            }
        } else if (attempt == recoveryConfiguration.getWarnAttempts() + 1 || LOGGER.isDebugEnabled()) {
            // the stack trace once, since the attempts continue for as long as the provider fails
            LOGGER.error("Unable to recreate the session of the listener of {} (attempt {}). It receives no messages "
                + "until the session is recreated, retrying in {}", listener, attempt, delay, failure);
        } else if (LOGGER.isErrorEnabled()) {
            LOGGER.error("Unable to recreate the session of the listener of {} (attempt {}). It receives no messages "
                + "until the session is recreated, retrying in {}: {}", listener, attempt, delay, describe(failure));
        }
    }

    /**
     * @param attempt the attempt that failed, from 1
     * @return the delay before the next attempt: the initial delay, doubled after each attempt up to the maximum
     */
    Duration delay(int attempt) {
        Duration initial = recoveryConfiguration.getInitialDelay();
        Duration max = recoveryConfiguration.getMaxDelay();
        Duration delay = initial;
        for (int i = 1; i < attempt && delay.compareTo(max) < 0; i++) {
            delay = delay.multipliedBy(2);
        }
        return delay.compareTo(max) > 0 ? max : delay;
    }

    private void schedule(Runnable recovery, Duration delay, JMSListener listener) {
        try {
            recoveryExecutor().schedule(recovery, delay.toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException _) {
            // the registry shut down
            forgetCheck(listener);
        }
    }

    /**
     * Checks the session of the listener after the provider reported an error, off the thread of the provider, which
     * may be the one that delivers messages to the listener. If a check is already under way, the error is kept, and
     * the session is checked again once it ends: the error may have come after the check found the session working.
     */
    private void checkSession(JMSListener listener, JMSException error) {
        synchronized (recovering) {
            if (!recovering.add(listener)) {
                reportedDuringCheck.put(listener, error);
                return;
            }
        }
        schedule(() -> recover(listener, error, 1), Duration.ZERO, listener);
    }

    /**
     * Ends the check of the session of the listener, unless an error was reported meanwhile, which checks it again.
     */
    private void endCheck(JMSListener listener) {
        JMSException reported;
        synchronized (recovering) {
            reported = reportedDuringCheck.remove(listener);
            if (reported == null) {
                recovering.remove(listener);
                return;
            }
        }
        schedule(() -> recover(listener, reported, 1), Duration.ZERO, listener);
    }

    private void forgetCheck(JMSListener listener) {
        synchronized (recovering) {
            recovering.remove(listener);
            reportedDuringCheck.remove(listener);
        }
    }

    /**
     * Waits for the checks of sessions scheduled so far, and those they schedule, to end: for the tests.
     *
     * @param timeout How long to wait at most
     * @throws InterruptedException if interrupted while waiting
     * @throws ExecutionException if waiting for the checks fails
     * @throws TimeoutException if the checks do not end in time
     */
    void awaitChecks(Duration timeout) throws InterruptedException, ExecutionException, TimeoutException {
        long deadline = System.nanoTime() + timeout.toNanos();
        do {
            ScheduledExecutorService executor;
            synchronized (this) {
                executor = recoveryExecutor;
            }
            if (executor != null) {
                // one thread: the checks scheduled before run first
                executor.submit(() -> { }).get(Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            }
            if (recovering.isEmpty()) {
                return;
            }
        } while (System.nanoTime() < deadline);
        throw new TimeoutException("The checks of the sessions did not end");
    }

    private synchronized ScheduledExecutorService recoveryExecutor() {
        if (shutdown) {
            throw new RejectedExecutionException("The listener registry shut down");
        }
        if (recoveryExecutor == null) {
            recoveryExecutor = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "jms-listener-recovery");
                thread.setDaemon(true);
                return thread;
            });
        }
        return recoveryExecutor;
    }

    private static String describe(Exception error) {
        Throwable cause = error instanceof JMSException jmsException && jmsException.getLinkedException() != null
            ? jmsException.getLinkedException()
            : error.getCause();
        return cause == null || cause == error ? String.valueOf(error) : error + " (caused by " + cause + ")";
    }

    /**
     * Creates and registers a new listener to be managed by Micronaut JMS, optionally with a named topic
     * subscription, on a connection the registry opens. The connection comes from the pool, unless the
     * subscription {@link JMSTopicSubscription#requiresDedicatedConnection() requires a dedicated connection}:
     * then it is a new connection from the pool's factory with the subscription's client ID, which the registry
     * closes when the listener shuts down or when registration fails. A pooled connection is returned to its pool
     * when registration fails.
     *
     * @param connectionPool - the pool that provides the listener's connection
     * @param destinationType - the {@link JMSDestinationType} of the target destination
     * @param destination - the name of the target destination
     * @param transacted - whether the listener should commit the transaction once the message is received
     * @param acknowledgeMode - whether the message receipt should be acknowledged
     * @param delegate - the underlying handler to delegate to
     * @param executor - the {@link ExecutorService} to perform the message handling logic on.
     * @param autoStart -  whether the listener should be automatically started when registered
     * @param messageSelector - the message selector for the listener
     * @param subscription - the named topic subscription, or {@code null}
     * @return the listener that has been registered
     * @throws JMSException - if the connection cannot be opened or the listener fails to start
     * @since 5.2.0
     */
    @SuppressWarnings("java:S107") // extends the existing register overload with the subscription
    public JMSListener register(
            JMSConnectionPool connectionPool,
            JMSDestinationType destinationType,
            String destination,
            final boolean transacted,
            final int acknowledgeMode,
            MessageListener delegate,
            ExecutorService executor,
            boolean autoStart,
            Optional<String> messageSelector,
            @Nullable JMSTopicSubscription subscription) throws JMSException {
        return register(connectionPool, destinationType, destination, transacted, acknowledgeMode, delegate, executor,
            autoStart, messageSelector, subscription, 1).get(0);
    }

    /**
     * Creates and registers the consumers of a destination, each a listener with its own session, on one
     * connection that the registry opens: a connection from the pool, unless the subscription
     * {@link JMSTopicSubscription#requiresDedicatedConnection() requires a dedicated connection}, in which case it
     * is a new connection from the pool's factory with the subscription's client ID. All the consumers share that
     * connection, so they take a single pooled connection however many there are.
     *
     * <p>Registration stops at the first consumer that fails: the consumers already registered are stopped, the
     * connection is returned to its pool or closed, and the failure is thrown, so that either every consumer is
     * registered or none is.</p>
     *
     * @param connectionPool - the pool that provides the listeners' connection
     * @param destinationType - the {@link JMSDestinationType} of the target destination
     * @param destination - the name of the target destination
     * @param transacted - whether the listener should commit the transaction once the message is received
     * @param acknowledgeMode - whether the message receipt should be acknowledged
     * @param delegate - the underlying handler to delegate to, called by every consumer
     * @param executor - the {@link ExecutorService} to perform the message handling logic on.
     * @param autoStart -  whether the listeners should be automatically started when registered
     * @param messageSelector - the message selector for the listeners
     * @param subscription - the named topic subscription, or {@code null}
     * @param consumers - the number of consumers, at least 1
     * @return the listeners that have been registered, one per consumer
     * @throws JMSException - if the connection cannot be opened or a listener fails to start
     * @throws IllegalArgumentException - if {@code consumers} is less than 1
     * @since 5.2.0
     */
    @SuppressWarnings("java:S107") // extends the register overload with the number of consumers
    public List<JMSListener> register(
            JMSConnectionPool connectionPool,
            JMSDestinationType destinationType,
            String destination,
            final boolean transacted,
            final int acknowledgeMode,
            MessageListener delegate,
            ExecutorService executor,
            boolean autoStart,
            Optional<String> messageSelector,
            @Nullable JMSTopicSubscription subscription,
            int consumers) throws JMSException {
        if (consumers < 1) {
            throw new IllegalArgumentException("The listener of " + destination + " must have at least one consumer, but consumers = " + consumers);
        }
        Connection connection = openConnection(connectionPool, subscription);
        List<JMSListener> registered = new ArrayList<>(consumers);
        try {
            for (int i = 0; i < consumers; i++) {
                registered.add(register(connection, destinationType, destination, transacted, acknowledgeMode,
                    delegate, executor, autoStart, messageSelector, subscription));
            }
            return registered;
        } catch (JMSException | RuntimeException e) {
            unregister(registered, connection, e);
            throw e;
        }
    }

    private static Connection openConnection(JMSConnectionPool connectionPool,
                                             @Nullable JMSTopicSubscription subscription) throws JMSException {
        if (subscription == null || !subscription.requiresDedicatedConnection()) {
            return connectionPool.createConnection();
        }
        // the client ID must be set before the connection is used, so it can't come from the pool
        Connection connection = connectionPool.getConnectionFactory().createConnection();
        try {
            connection.setClientID(subscription.effectiveClientId());
            return connection;
        } catch (JMSException | RuntimeException e) {
            close(connection, e);
            throw e;
        }
    }

    /**
     * Stops the given listeners after a failed registration and gives back their connection. As on shutdown, a
     * pooled connection stays out of the pool if a listener fails to stop, since it may still hold its session.
     */
    private void unregister(List<JMSListener> registered, Connection connection, Exception failure) {
        boolean stopped = true;
        for (JMSListener listener : registered) {
            listeners.remove(listener);
            pooledConnections.remove(listener);
            dedicatedConnections.remove(listener);
            stopListeningForErrors(listener);
            try {
                listener.stop();
            } catch (JMSException | RuntimeException stopFailure) {
                failure.addSuppressed(stopFailure);
                stopped = false;
            }
        }
        if (stopped || !(connection instanceof PooledObject<?>)) {
            close(connection, failure);
        }
    }

    private static void close(Connection connection, Exception failure) {
        try {
            connection.close();
        } catch (JMSException | RuntimeException closeFailure) {
            failure.addSuppressed(closeFailure);
        }
    }

    /**
     * Takes the listeners that the predicate selects out of this registry, still running: this registry no longer
     * stops them, gives back their connection or recovers their session. Another registry takes them over with
     * {@link #adopt(HandedOver)}. In development mode the registry is recreated to restart the listeners of the
     * annotated methods, and the listeners that other code registered are handed over to the new registry, so that
     * they keep running. They keep the global handlers and observers this registry gave them.
     *
     * @param selected Selects the listeners to hand over
     * @return The listeners handed over
     * @since 5.3.0
     */
    @Internal
    public HandedOver handOver(Predicate<JMSListener> selected) {
        List<JMSListener> taken = new ArrayList<>();
        Map<JMSListener, Connection> listenedTo = new IdentityHashMap<>();
        Map<Connection, HandOverErrors> handOverErrors = new IdentityHashMap<>();
        Set<JMSListener> wasRecovering = Collections.newSetFromMap(new IdentityHashMap<>());
        synchronized (listeners) {
            for (JMSListener listener : listeners) {
                if (selected.test(listener)) {
                    taken.add(listener);
                }
            }
            for (JMSListener listener : taken) {
                // until another registry adopts the listener, an exception listener keeps the errors of its connection,
                // which neither registry hears, including those that reach the exception listener of this registry
                // from now on. Set while the listener is still here: an error reported before has started a
                // recovery, which the registry that adopts it goes on with
                Connection connection = keepErrors(listener, handOverErrors);
                if (connection != null) {
                    listenedTo.put(listener, connection);
                }
                if (recovering.contains(listener)) {
                    wasRecovering.add(listener);
                }
            }
            listeners.removeAll(taken);
        }
        List<HandedOver.Entry> entries = new ArrayList<>(taken.size());
        for (JMSListener listener : taken) {
            // a recovery this registry scheduled stops at its next attempt, as the listener is no longer here: the
            // registry that adopts it goes on
            stopListeningForErrors(listener);
            Connection connection = listenedTo.get(listener);
            entries.add(new HandedOver.Entry(listener, pooledConnections.remove(listener),
                dedicatedConnections.remove(listener), connection, connection == null ? null : handOverErrors.get(connection),
                wasRecovering.contains(listener)));
        }
        return new HandedOver(entries);
    }

    /**
     * Leaves an exception listener on the connection whose errors the listener checks its session on, which keeps them
     * until another registry adopts the listener, and lets the exception listener of this registry give it the errors
     * that a callback of the provider started before brings.
     *
     * @return The connection, or {@code null} if the listener checks its session on no connection
     */
    private @Nullable Connection keepErrors(JMSListener listener, Map<Connection, HandOverErrors> handOverErrors) {
        ConnectionErrors errors = null;
        synchronized (connectionErrors) {
            for (ConnectionErrors candidate : connectionErrors.values()) {
                if (candidate.consumers.contains(listener)) {
                    errors = candidate;
                    break;
                }
            }
        }
        if (errors == null) {
            return null;
        }
        HandOverErrors kept = handOverErrors.computeIfAbsent(errors.connection, HandOverErrors::install);
        if (kept != null && !errors.handOvers.contains(kept)) {
            errors.handOvers.removeIf(HandOverErrors::isSpent);
            errors.handOvers.add(kept);
        }
        return errors.connection;
    }

    /**
     * Takes over the listeners that another registry {@link #handOver(Predicate) handed over}, as if they had been
     * registered here: this registry stops them, gives back their connection and recovers their session. A registry
     * that has shut down stops them at once.
     *
     * @param handedOver The listeners another registry handed over
     * @since 5.3.0
     */
    @Internal
    public void adopt(HandedOver handedOver) {
        // under the lock that shutdown takes as it starts, so that it either stops the listeners taken here or they
        // are stopped at once
        synchronized (this) {
            if (!shutdown) {
                // every listener first, so that the exception listener of each connection checks all of its listeners
                // before the one the hand-over left stops keeping the errors
                handedOver.entries.forEach(this::take);
                Map<HandOverErrors, JMSException> reported = new IdentityHashMap<>();
                for (HandedOver.Entry entry : handedOver.entries) {
                    JMSException error = null;
                    if (entry.handOverErrors != null) {
                        // once for each hand-over, also where it kept no error
                        if (reported.containsKey(entry.handOverErrors)) {
                            error = reported.get(entry.handOverErrors);
                        } else {
                            error = claim(entry.handOverErrors, entry.listenedTo);
                            reported.put(entry.handOverErrors, error);
                        }
                    }
                    checkAdopted(entry, error);
                }
                return;
            }
        }
        handedOver.stop();
    }

    private void take(HandedOver.Entry entry) {
        listeners.add(entry.listener);
        if (entry.pooled != null) {
            pooledConnections.put(entry.listener, entry.pooled);
        }
        if (entry.dedicated != null) {
            dedicatedConnections.put(entry.listener, entry.dedicated);
        }
        if (entry.listenedTo != null && recoveryConfiguration.isEnabled()) {
            // in front of the exception listener the hand-over left, which still keeps the errors until it is claimed
            listenForErrors(entry.listenedTo, entry.listener);
        }
    }

    /**
     * Takes the exception listener a hand-over left off the connection, and returns the first error it kept: one
     * that reaches it afterwards lets the listeners of the connection here check their session.
     */
    private @Nullable JMSException claim(HandOverErrors handOverErrors, Connection connection) {
        ConnectionErrors errors;
        synchronized (connectionErrors) {
            errors = connectionErrors.get(connection);
        }
        handOverErrors.detach(connection);
        return handOverErrors.claim(errors);
    }

    /**
     * Checks the session of a listener adopted here if an error was reported while no registry listened to its
     * connection, if the registry that handed it over was recovering it, or if nothing kept the errors meanwhile. Its
     * session is not probed otherwise, as it may be delivering a message on the thread of the provider.
     */
    private void checkAdopted(HandedOver.Entry entry, @Nullable JMSException reported) {
        if (entry.listenedTo == null || !recoveryConfiguration.isEnabled()) {
            return;
        }
        if (reported != null) {
            checkSession(entry.listener, reported);
        } else if (entry.recovering) {
            checkSession(entry.listener, new JMSException("The session of the listener was being recovered when it was handed over"));
        } else if (entry.handOverErrors == null || !listensForErrors(entry.listener)) {
            // an error may have been missed, and may be missed from now on: the session is checked once
            checkSession(entry.listener, new JMSException("The errors of the connection of the listener were not kept while it was handed over"));
        }
    }

    private boolean listensForErrors(JMSListener listener) {
        synchronized (connectionErrors) {
            for (ConnectionErrors errors : connectionErrors.values()) {
                if (errors.consumers.contains(listener)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Shuts down all registered {@link JMSListener}s, returns the pooled connections they were registered with
     * to their pool and closes their dedicated connections, each connection once however many listeners share it.
     * If a listener fails to shut down then it is logged and skipped, and its pooled connection is not returned
     * to the pool, since it may still hold the listener's session.
     */
    @PreDestroy
    public void shutdown() {
        synchronized (this) {
            shutdown = true;
            if (recoveryExecutor != null) {
                recoveryExecutor.shutdownNow();
                recoveryExecutor = null;
            }
        }
        Set<PooledObject<?>> stopped = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<PooledObject<?>> failed = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<Connection> dedicated = Collections.newSetFromMap(new IdentityHashMap<>());
        listeners.forEach(listener -> stop(listener, stopped, failed, dedicated));
        listeners.clear();
        pooledConnections.clear();
        dedicatedConnections.clear();
        synchronized (recovering) {
            recovering.clear();
            reportedDuringCheck.clear();
        }
        List<ConnectionErrors> listened;
        synchronized (connectionErrors) {
            listened = new ArrayList<>(connectionErrors.values());
            connectionErrors.clear();
        }
        listened.forEach(ConnectionErrors::restore);
        for (Connection connection : dedicated) {
            try {
                connection.close();
            } catch (JMSException e) {
                LOGGER.error("Failed to close a dedicated listener connection", e);
            }
        }
        stopped.removeAll(failed);
        for (PooledObject<?> connection : stopped) {
            try {
                connection.close();
            } catch (JMSException e) {
                LOGGER.error("Failed to return a listener connection to its pool", e);
            }
        }
    }

    private void stop(JMSListener listener, Set<PooledObject<?>> stopped, Set<PooledObject<?>> failed, Set<Connection> dedicated) {
        PooledObject<?> connection = pooledConnections.get(listener);
        try {
            listener.stop();
            if (connection != null) {
                stopped.add(connection);
            }
        } catch (JMSException e) {
            LOGGER.error("Failed to shutdown listener", e);
            if (connection != null) {
                failed.add(connection);
            }
        }
        Connection dedicatedConnection = dedicatedConnections.get(listener);
        if (dedicatedConnection != null) {
            dedicated.add(dedicatedConnection);
        }
    }

    /**
     * Takes the exception listener out of those of the connection: where the exception listeners of registries, set in
     * front of it by hand-overs and adoptions, forward to it, the one in front forwards to what it forwarded to.
     *
     * @param connection The connection
     * @param removed The exception listener to take out
     * @throws JMSException if the provider fails to give or set the exception listener of the connection
     */
    private static void unlink(Connection connection, ChainedExceptionListener removed) throws JMSException {
        ExceptionListener current = connection.getExceptionListener();
        if (current == removed) {
            connection.setExceptionListener(removed.previous());
            return;
        }
        Set<ExceptionListener> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        while (current instanceof ChainedExceptionListener chained && visited.add(chained)) {
            if (chained.previous() == removed) {
                // before the one in front forwards past it, as a callback reads where it forwards to before the
                // hand-overs it gives errors to
                takeOverRelays(chained, removed);
                chained.previous(removed.previous());
                return;
            }
            current = chained.previous();
        }
        // otherwise another exception listener replaced it, and may forward to it
    }

    /**
     * A callback of the provider that read the exception listener in front no longer reaches the one taken out from
     * behind it: the one in front gives the errors to the hand-overs that one gave them to.
     */
    private static void takeOverRelays(ChainedExceptionListener front, ChainedExceptionListener removed) {
        // a hand-over gives the errors on to those it relays itself
        List<HandOverErrors> taken = removed instanceof HandOverErrors handOver ? List.of(handOver) : removed.handOvers();
        addRelays(front.handOvers(), taken, front, Collections.newSetFromMap(new IdentityHashMap<>()));
    }

    /**
     * Adds hand-overs to those an exception listener relays the errors to, in place of a hand-over that leads to no
     * registry of its own any more, as the registry that adopted its listeners retired, the hand-overs that one relays.
     *
     * @param relays The hand-overs the exception listener relays the errors to
     * @param added The hand-overs to add
     * @param owner The exception listener, which is not added to its own
     * @param seen The hand-overs looked at already
     */
    private static void addRelays(List<HandOverErrors> relays, Collection<HandOverErrors> added, ChainedExceptionListener owner,
                                  Set<HandOverErrors> seen) {
        for (HandOverErrors relayed : added) {
            if (relayed == owner || !seen.add(relayed)) {
                continue;
            }
            if (relayed.isOnlyRelaying()) {
                addRelays(relays, relayed.handOvers, owner, seen);
            } else if (!relays.contains(relayed)) {
                relays.add(relayed);
            }
        }
        relays.removeIf(HandOverErrors::isSpent);
    }

    /**
     * An exception listener of this registry, which forwards the errors to the exception listener that was set before.
     */
    private sealed interface ChainedExceptionListener extends ExceptionListener permits ConnectionErrors, HandOverErrors {

        @Nullable ExceptionListener previous();

        void previous(@Nullable ExceptionListener previous);

        /**
         * @return The hand-overs this gives the errors it receives to, which give them on to the registries that adopted
         * their listeners: those that took listeners of this registry, and those of the exception listeners taken out
         * from behind this, which a callback of the provider that read this would no longer reach
         */
        List<HandOverErrors> handOvers();

        /**
         * Receives an error that the exception listener of a registry in front of this forwards, rather than one the
         * provider reports to this: that registry, and those it reached, have already heard it.
         *
         * @param exception The error
         * @param heard The exception listeners of registries that heard the error already
         */
        void forwarded(JMSException exception, Set<ChainedExceptionListener> heard);

        /**
         * Forwards the error to the exception listener that was set before.
         *
         * @param next The exception listener that was set before, as it was read before the error was given to the
         * hand-overs
         * @param exception The error
         * @param heard The exception listeners of registries that heard the error already
         */
        static void forward(@Nullable ExceptionListener next, JMSException exception, Set<ChainedExceptionListener> heard) {
            if (next instanceof ChainedExceptionListener chained) {
                chained.forwarded(exception, heard);
            } else if (next != null) {
                next.onException(exception);
            }
        }
    }

    /**
     * The exception listener of a connection, which forwards the errors to the exception listener that was set before
     * and lets the listeners of the connection check their session.
     */
    private final class ConnectionErrors implements ChainedExceptionListener {

        private final Connection connection;
        private final AtomicReference<@Nullable ExceptionListener> previous;
        private final Set<JMSListener> consumers = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
        /**
         * The exception listeners hand-overs left for listeners taken from this one, which an error reaching this
         * still goes to.
         */
        private final List<HandOverErrors> handOvers = new CopyOnWriteArrayList<>();
        /**
         * Whether the registry no longer listens to the connection through this: it still relays the errors of a
         * callback the provider started before to the hand-overs that took its listeners.
         */
        private volatile boolean retired;
        /**
         * The hand-overs whose listeners this registry adopted, which lead late errors here.
         */
        private final List<HandOverErrors> adoptedThrough = new CopyOnWriteArrayList<>();

        private ConnectionErrors(Connection connection, @Nullable ExceptionListener previous) {
            this.connection = connection;
            this.previous = new AtomicReference<>(previous);
        }

        @Override
        public @Nullable ExceptionListener previous() {
            return previous.get();
        }

        @Override
        public void previous(@Nullable ExceptionListener previous) {
            this.previous.set(previous);
        }

        @Override
        public List<HandOverErrors> handOvers() {
            return handOvers;
        }

        @Override
        public void onException(JMSException exception) {
            receive(exception, Collections.newSetFromMap(new IdentityHashMap<>()));
        }

        @Override
        public void forwarded(JMSException exception, Set<ChainedExceptionListener> heard) {
            receive(exception, heard);
        }

        /**
         * @param heard The exception listeners of registries that heard the error already: those in front of this, which
         * forwarded it, and those it reached through hand-overs
         */
        private void receive(JMSException exception, Set<ChainedExceptionListener> heard) {
            // before the exception listener set before, which may take as long as it likes: a hand-over meanwhile
            // would take the listeners of this connection before they hear of the error. The hand-overs are read after
            // the listeners, so that a listener a hand-over took is in either
            // where it forwards to is read first: an exception listener taken out from behind this has given its
            // hand-overs to this by the time this forwards past it
            ExceptionListener next = previous.get();
            hear(exception, heard);
            ChainedExceptionListener.forward(next, exception, heard);
        }

        /**
         * Lets the listeners of this connection check their session, and gives the error to the hand-overs that took
         * listeners of it, which give it on to the registries that adopted them, however many times they were handed over.
         *
         * @param heard The exception listeners of registries that heard the error already, which a listener handed back
         * to a registry it was taken from would reach again
         */
        private void hear(JMSException exception, Set<ChainedExceptionListener> heard) {
            if (!heard.add(this)) {
                return;
            }
            checkSessions(exception);
            for (HandOverErrors handOver : handOvers) {
                handOver.keep(exception, heard);
            }
        }

        private void checkSessions(JMSException error) {
            List<JMSListener> affected;
            synchronized (consumers) {
                affected = new ArrayList<>(consumers);
            }
            for (JMSListener listener : affected) {
                checkSession(listener, error);
            }
        }

        private void restore() {
            retired = true;
            // the hand-overs whose listeners this registry adopted relay the errors to those that took them from here, so
            // that a late callback reaches the registries that hold them now, and this registry is let go
            for (HandOverErrors handOver : adoptedThrough) {
                handOver.release(this);
            }
            adoptedThrough.clear();
            try {
                unlink(connection, this);
            } catch (JMSException | RuntimeException e) {
                LOGGER.debug("Unable to restore the exception listener of connection {}: {}", connection, e.getMessage());
            }
        }
    }

    /**
     * The exception listener a hand-over leaves on a connection until another registry adopts its listeners: it keeps
     * the first error the provider reports meanwhile, which neither registry hears, and forwards every error to the
     * exception listener that was set before. Once the registry that adopts the listeners {@link #claim(ConnectionErrors)
     * claims} it, an error that still reaches it, from a callback the provider had started, goes to that registry.
     */
    private static final class HandOverErrors implements ChainedExceptionListener {

        private final AtomicReference<@Nullable ExceptionListener> previous;
        private @Nullable JMSException reported;
        private boolean claimed;
        /**
         * The exception listener of the registry that adopted the listeners, which a late error goes to, and which
         * relays it to the hand-overs that took them from there
         */
        private @Nullable ConnectionErrors adopter;
        /**
         * The hand-overs of the exception listeners taken out from behind this, which an error reaching this still goes
         * to.
         */
        private final List<HandOverErrors> handOvers = new CopyOnWriteArrayList<>();

        private HandOverErrors(@Nullable ExceptionListener previous) {
            this.previous = new AtomicReference<>(previous);
        }

        @Override
        public @Nullable ExceptionListener previous() {
            return previous.get();
        }

        @Override
        public void previous(@Nullable ExceptionListener previous) {
            this.previous.set(previous);
        }

        @Override
        public List<HandOverErrors> handOvers() {
            return handOvers;
        }

        private static @Nullable HandOverErrors install(Connection connection) {
            try {
                HandOverErrors errors = new HandOverErrors(connection.getExceptionListener());
                connection.setExceptionListener(errors);
                return errors;
            } catch (JMSException | RuntimeException e) {
                LOGGER.debug("Unable to keep the errors of connection {} until its listeners are adopted: {}", connection, e.getMessage());
                return null;
            }
        }

        /**
         * Takes this off the connection: it gives the connection the exception listener that was set before back, or,
         * when the exception listener of a registry was set in front of this, lets that one forward to it.
         */
        private void detach(Connection connection) {
            try {
                unlink(connection, this);
            } catch (JMSException | RuntimeException e) {
                LOGGER.debug("Unable to restore the exception listener of connection {}: {}", connection, e.getMessage());
            }
        }

        /**
         * Stops keeping the errors, and returns the first one it kept.
         *
         * @param adopter The exception listener of the registry that adopted the listeners, which an error that still
         * reaches this goes to, or {@code null}
         * @return The first error reported meanwhile, or {@code null}
         */
        private @Nullable JMSException claim(@Nullable ConnectionErrors adopter) {
            JMSException kept;
            synchronized (this) {
                claimed = true;
                this.adopter = adopter;
                kept = reported;
            }
            if (adopter != null) {
                adopter.adoptedThrough.add(this);
            }
            return kept;
        }

        /**
         * Lets go of the registry that adopted the listeners, as it retired, and relays the errors to the hand-overs
         * that took them from it instead.
         *
         * @param retired The exception listener of the registry that retired
         */
        private void release(ConnectionErrors retired) {
            synchronized (this) {
                if (adopter != retired) {
                    return;
                }
            }
            // the hand-overs first, so that an error meanwhile reaches the registries either way
            addRelays(handOvers, retired.handOvers, this, Collections.newSetFromMap(new IdentityHashMap<>()));
            synchronized (this) {
                if (adopter == retired) {
                    adopter = null;
                }
            }
        }

        /**
         * @return Whether this only relays the errors to other hand-overs, as the registry that adopted its listeners
         * retired
         */
        private synchronized boolean isOnlyRelaying() {
            return claimed && adopter == null;
        }

        @Override
        public void onException(JMSException exception) {
            // before the exception listener set before, which may take as long as it likes
            Set<ChainedExceptionListener> heard = Collections.newSetFromMap(new IdentityHashMap<>());
            ExceptionListener next = previous.get();
            keep(exception, heard);
            ChainedExceptionListener.forward(next, exception, heard);
        }

        @Override
        public void forwarded(JMSException exception, Set<ChainedExceptionListener> heard) {
            ExceptionListener next = previous.get();
            keep(exception, heard);
            ChainedExceptionListener.forward(next, exception, heard);
        }

        /**
         * Keeps the first error until the registry that adopts the listeners claims it, and gives it the errors
         * afterwards, which a callback the provider started before the adoption brings, unless that registry heard them
         * already.
         *
         * @param exception The error
         * @param heard The exception listeners of registries that heard the error already
         */
        private void keep(JMSException exception, Set<ChainedExceptionListener> heard) {
            if (!heard.add(this)) {
                return;
            }
            ConnectionErrors late;
            synchronized (this) {
                late = adopter;
                if (!claimed && reported == null) {
                    reported = exception;
                }
            }
            if (late != null) {
                late.hear(exception, heard);
            }
            for (HandOverErrors relayed : handOvers) {
                relayed.keep(exception, heard);
            }
        }

        /**
         * Whether this leads no error to a registry that listens to the connection any more: then the exception listener
         * of a registry that keeps on running need not keep it, nor the registries it leads to.
         *
         * @return Whether it is spent
         */
        private boolean isSpent() {
            return isSpent(Collections.newSetFromMap(new IdentityHashMap<>()));
        }

        /**
         * @param seen The hand-overs looked at already, as a listener handed back leads to one again
         * @return Whether it is spent
         */
        private boolean isSpent(Set<HandOverErrors> seen) {
            if (!seen.add(this)) {
                return true;
            }
            ConnectionErrors next;
            synchronized (this) {
                if (!claimed) {
                    return false;
                }
                next = adopter;
            }
            if (next != null && (!next.retired || !allSpent(next.handOvers, seen))) {
                return false;
            }
            return allSpent(handOvers, seen);
        }

        private static boolean allSpent(List<HandOverErrors> handOvers, Set<HandOverErrors> seen) {
            for (HandOverErrors handOver : handOvers) {
                if (!handOver.isSpent(seen)) {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * The running listeners a registry {@link #handOver(Predicate) handed over}, with the connections it held for them,
     * for another registry to {@link #adopt(HandedOver) adopt}.
     *
     * @since 5.3.0
     */
    @Internal
    public static final class HandedOver {

        private final List<Entry> entries;

        private HandedOver(List<Entry> entries) {
            this.entries = entries;
        }

        /**
         * @return Whether no listener was handed over
         */
        public boolean isEmpty() {
            return entries.isEmpty();
        }

        /**
         * Stops the listeners, gives their pooled connections back and closes their dedicated connections, as the
         * registry that held them would have on shutdown.
         */
        private void stop() {
            for (Entry entry : entries) {
                if (entry.handOverErrors != null && entry.listenedTo != null) {
                    entry.handOverErrors.detach(entry.listenedTo);
                    entry.handOverErrors.claim(null);
                }
            }
            Set<PooledObject<?>> released = Collections.newSetFromMap(new IdentityHashMap<>());
            Set<PooledObject<?>> failed = Collections.newSetFromMap(new IdentityHashMap<>());
            Set<Connection> dedicated = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Entry entry : entries) {
                // a pooled connection whose listener failed to stop may still hold its session: it is not given back
                Set<PooledObject<?>> outcome = stop(entry.listener) ? released : failed;
                if (entry.pooled != null) {
                    outcome.add(entry.pooled);
                }
                if (entry.dedicated != null) {
                    dedicated.add(entry.dedicated);
                }
            }
            released.removeAll(failed);
            released.forEach(connection -> close(connection, "Failed to return a listener connection to its pool"));
            dedicated.forEach(connection -> close(connection, "Failed to close a dedicated listener connection"));
        }

        private static boolean stop(JMSListener listener) {
            try {
                listener.stop();
                return true;
            } catch (JMSException | RuntimeException e) {
                LOGGER.error("Failed to shutdown listener", e);
                return false;
            }
        }

        private static void close(PooledObject<?> connection, String failure) {
            try {
                connection.close();
            } catch (JMSException | RuntimeException e) {
                LOGGER.error(failure, e);
            }
        }

        private static void close(Connection connection, String failure) {
            try {
                connection.close();
            } catch (JMSException | RuntimeException e) {
                LOGGER.error(failure, e);
            }
        }

        /**
         * A listener handed over.
         *
         * @param listener The listener
         * @param pooled The pooled connection to give back once it stops, or {@code null}
         * @param dedicated The dedicated connection to close once it stops, or {@code null}
         * @param listenedTo The connection whose errors make it check its session, or {@code null}
         * @param handOverErrors The exception listener left on that connection until the listener is adopted, or
         * {@code null}
         * @param recovering Whether the registry that handed it over was recovering its session
         */
        private record Entry(JMSListener listener, @Nullable PooledObject<?> pooled, @Nullable Connection dedicated,
                             @Nullable Connection listenedTo, @Nullable HandOverErrors handOverErrors, boolean recovering) {
        }
    }
}

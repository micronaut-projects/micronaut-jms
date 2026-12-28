package io.micronaut.jms.listener;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.jms.configuration.properties.JMSListenerRecoveryConfiguration;
import io.micronaut.jms.model.JMSDestinationType;
import io.micronaut.jms.pool.JMSConnectionPool;
import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.ExceptionListener;
import jakarta.jms.JMSException;
import jakarta.jms.Message;
import jakarta.jms.MessageConsumer;
import jakarta.jms.MessageListener;
import jakarta.jms.Session;
import jakarta.jms.TopicSubscriber;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.List;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ListenerRecoveryTest {

    private static final JMSException SESSION_DIED = new JMSException("JMS-120: Dequeue failed");

    @Test
    void aConsumerWhoseSessionFailedRecreatesItsSessionAndConsumerOnTheSameConnection() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSConnectionPool pool = new JMSConnectionPool(broker.connectionFactory, 0, 1);
        JMSListenerRegistry registry = registry(recovery(true, 3, Duration.ofMillis(1)));
        List<Session> handledWith = new CopyOnWriteArrayList<>();
        SessionAwareMessageListener delegate = (message, session) -> handledWith.add(session);

        registry.register(pool, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE, delegate,
            null, true, Optional.empty(), null, 2);
        StubSession failed = broker.sessions.get(0);
        StubSession working = broker.sessions.get(1);
        failed.broken = true;
        broker.reportError(SESSION_DIED);

        await(() -> broker.sessions.size() == 3 && broker.sessions.get(2).consumers.size() == 1);
        StubSession recreated = broker.sessions.get(2);
        assertTrue(failed.closed, "the failed session is closed");
        assertTrue(failed.consumers.get(0).closed, "the failed consumer is closed");
        assertFalse(working.closed, "a consumer whose session works keeps it");
        assertEquals(1, broker.connections.size(), "the session is recreated on the same connection");
        assertEquals(List.of("orders"), recreated.queues);

        recreated.consumers.get(0).deliver(message());
        assertEquals(List.of(recreated.session), handledWith, "the message is handled with the recreated session");
        registry.shutdown();
        assertTrue(recreated.closed);
    }

    @Test
    void anErrorThatLeavesTheSessionUsableDoesNotRecreateIt() throws JMSException {
        StubBroker broker = new StubBroker();
        List<JMSException> forwarded = new CopyOnWriteArrayList<>();
        ExceptionListener previous = forwarded::add;
        broker.exceptionListener = previous;
        JMSListenerRegistry registry = registry(recovery(true, 3, Duration.ofMillis(1)));
        JMSListener listener = registry.register(broker.connection, JMSDestinationType.QUEUE, "orders", false,
            Session.AUTO_ACKNOWLEDGE, message -> { }, null, true, Optional.empty(), null);
        // for example ActiveMQ Classic, which reports a rejected asynchronous send while the connection still works
        JMSException rejectedSend = new JMSException("Rejected asynchronous send");

        broker.reportError(rejectedSend);
        registry.recover(listener, rejectedSend, 1);

        assertEquals(List.of(rejectedSend), forwarded, "the error still reaches the exception listener set before");
        assertEquals(1, broker.sessions.size(), "the session is not recreated");
        assertFalse(broker.sessions.get(0).closed);
        registry.shutdown();
    }

    @Test
    void theRegistryGivesTheConnectionItsPreviousExceptionListenerBackOnShutdown() throws JMSException {
        StubBroker broker = new StubBroker();
        ExceptionListener previous = e -> { };
        broker.exceptionListener = previous;
        JMSListenerRegistry registry = registry(recovery(true, 3, Duration.ofMillis(1)));
        registry.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);

        assertNotSame(previous, broker.exceptionListener);
        registry.shutdown();

        assertSame(previous, broker.exceptionListener);
    }

    @Test
    void aFailedAttemptIsRetriedAfterADelay() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry registry = registry(recovery(true, 5, Duration.ofMillis(1)));
        registry.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        broker.sessions.get(0).broken = true;
        broker.failedSessions.set(2);

        broker.reportError(SESSION_DIED);

        await(() -> broker.sessions.size() == 2 && broker.sessions.get(1).consumers.size() == 1);
        assertEquals(4, broker.sessionAttempts.get(), "the registration, two failed attempts and the one that worked");
        assertEquals(1, broker.sessions.get(1).consumers.size());
        registry.shutdown();
    }

    @Test
    void aConsumerKeepsRetryingAfterTheWarnAttemptsWithoutAnotherError() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry registry = registry(recovery(true, 2, Duration.ofMillis(1)));
        registry.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        broker.sessions.get(0).broken = true;
        // like Oracle AQ, whose ping no longer reports anything once the failed session is closed
        broker.failedSessions.set(5);

        broker.reportError(SESSION_DIED);

        await(() -> broker.sessions.size() == 2 && broker.sessions.get(1).consumers.size() == 1);
        assertEquals(7, broker.sessionAttempts.get(), "the registration, five failed attempts and the one that worked");
        registry.shutdown();
    }

    @Test
    void theWarnAttemptsAreLoggedAsWarningsAndOnlyTheFirstErrorHasAStackTrace() throws JMSException {
        Logger logger = (Logger) LoggerFactory.getLogger(JMSListenerRegistry.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        Level level = logger.getLevel();
        // without debug logging, which logs every stack trace
        logger.setLevel(Level.INFO);
        try {
            StubBroker broker = new StubBroker();
            JMSListenerRegistry registry = registry(recovery(true, 2, Duration.ofMillis(1)));
            registry.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
                message -> { }, null, true, Optional.empty(), null);
            broker.sessions.get(0).broken = true;
            broker.failedSessions.set(4);

            broker.reportError(SESSION_DIED);
            await(() -> broker.sessions.size() == 2 && broker.sessions.get(1).consumers.size() == 1);
            registry.shutdown();

            List<String> attempts = appender.list.stream()
                .filter(event -> event.getFormattedMessage().startsWith("Unable to recreate"))
                .map(event -> event.getLevel() + (event.getThrowableProxy() == null ? "" : "+trace"))
                .toList();
            assertEquals(List.of("WARN", "WARN", "ERROR+trace", "ERROR"), attempts);
        } finally {
            logger.setLevel(level);
            logger.detachAppender(appender);
        }
    }

    @Test
    void aListenerHandedOverKeepsRunningAndTheRegistryThatAdoptsItGoesOnRecoveringItsSession() throws JMSException {
        StubBroker broker = new StubBroker();
        // the first registry retries only after an hour
        JMSListenerRegistry previous = registry(recovery(true, 5, Duration.ofHours(1)));
        previous.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        broker.sessions.get(0).broken = true;
        broker.failedSessions.set(1);
        broker.reportError(SESSION_DIED);
        await(() -> broker.sessionAttempts.get() == 2);

        JMSListenerRegistry.HandedOver handedOver = previous.handOver(listener -> true);
        previous.shutdown();
        assertFalse(handedOver.isEmpty());
        assertEquals(2, broker.sessionAttempts.get(), "the registry that handed it over neither stopped it nor retried");

        JMSListenerRegistry next = registry(recovery(true, 5, Duration.ofMillis(1)));
        next.adopt(handedOver);

        await(() -> broker.sessions.size() == 2 && broker.sessions.get(1).consumers.size() == 1);
        next.shutdown();
        assertTrue(broker.sessions.get(1).closed, "the registry that adopted it stops it");
    }

    @Test
    void aSessionThatFailsBetweenTheHandOverAndTheAdoptionIsRecoveredByTheRegistryThatAdoptsIt() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry previous = registry(recovery(true, 5, Duration.ofMillis(1)));
        previous.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        JMSListenerRegistry.HandedOver handedOver = previous.handOver(listener -> true);
        previous.shutdown();

        // the only failure the provider reports, which neither registry listens to: what the hand-over left keeps it
        broker.sessions.get(0).broken = true;
        broker.reportError(SESSION_DIED);
        assertEquals(1, broker.sessionAttempts.get());

        JMSListenerRegistry next = registry(recovery(true, 5, Duration.ofMillis(1)));
        next.adopt(handedOver);

        await(() -> broker.sessions.size() == 2 && broker.sessions.get(1).consumers.size() == 1);
        next.shutdown();
    }

    @Test
    void aListenerHandedOverWithoutAFailureIsAdoptedWithoutProbingItsSession() throws Exception {
        StubBroker broker = new StubBroker();
        ExceptionListener application = e -> { };
        broker.exceptionListener = application;
        JMSListenerRegistry previous = registry(recovery(true, 5, Duration.ofMillis(1)));
        previous.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        JMSListenerRegistry.HandedOver handedOver = previous.handOver(listener -> true);
        previous.shutdown();
        JMSListenerRegistry next = registry(recovery(true, 5, Duration.ofMillis(1)));

        next.adopt(handedOver);
        next.awaitChecks(Duration.ofSeconds(5));

        // the session may be delivering a message on the thread of the provider: it is left alone
        assertEquals(List.of("orders"), broker.sessions.get(0).queues, "only the registration looked the destination up");
        next.shutdown();
        assertSame(application, broker.exceptionListener, "the exception listener of the application is given back");
    }

    @Test
    void aListenerWhoseConnectionErrorsCouldNotBeKeptDuringTheHandOverIsCheckedOnAdoption() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry previous = registry(recovery(true, 5, Duration.ofMillis(1)));
        previous.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        broker.exceptionListenerSupported = false;
        JMSListenerRegistry.HandedOver handedOver = previous.handOver(listener -> true);
        previous.shutdown();
        broker.sessions.get(0).broken = true;
        JMSListenerRegistry next = registry(recovery(true, 5, Duration.ofMillis(1)));

        next.adopt(handedOver);

        await(() -> broker.sessions.size() == 2 && broker.sessions.get(1).consumers.size() == 1);
        next.shutdown();
    }

    @Test
    void anErrorThatReachesTheHandOverAfterTheAdoptionGoesToTheRegistryThatAdoptedTheListeners() throws Exception {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry previous = registry(recovery(true, 5, Duration.ofMillis(1)));
        for (String queue : List.of("orders", "invoices")) {
            previous.register(broker.connection, JMSDestinationType.QUEUE, queue, false, Session.AUTO_ACKNOWLEDGE,
                message -> { }, null, true, Optional.empty(), null);
        }
        JMSListenerRegistry.HandedOver handedOver = previous.handOver(listener -> true);
        previous.shutdown();
        // a callback the provider started before the adoption replaced the exception listener
        ExceptionListener startedBefore = broker.exceptionListener;
        JMSListenerRegistry next = registry(recovery(true, 5, Duration.ofMillis(1)));
        next.adopt(handedOver);
        next.awaitChecks(Duration.ofSeconds(5));
        assertEquals(2, broker.sessions.size(), "no session was probed or recreated on adoption");

        broker.sessions.forEach(session -> session.broken = true);
        startedBefore.onException(SESSION_DIED);

        // both listeners of the connection check their session
        await(() -> broker.sessions.size() == 4
            && broker.sessions.get(2).consumers.size() == 1 && broker.sessions.get(3).consumers.size() == 1);
        next.shutdown();
    }

    @Test
    void registriesSharingAConnectionHandedOverAndAdoptedTogetherLeaveOnlyTheExceptionListenerOfTheApplication() throws Exception {
        StubBroker broker = new StubBroker();
        ExceptionListener application = e -> { };
        broker.exceptionListener = application;
        List<JMSListenerRegistry> previous = List.of(registry(recovery(true, 5, Duration.ofMillis(1))),
            registry(recovery(true, 5, Duration.ofMillis(1))));
        for (JMSListenerRegistry registry : previous) {
            registry.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
                message -> { }, null, true, Optional.empty(), null);
        }
        List<JMSListenerRegistry.HandedOver> handedOver = previous.stream().map(registry -> registry.handOver(listener -> true)).toList();
        List<JMSListenerRegistry> next = List.of(registry(recovery(true, 5, Duration.ofMillis(1))),
            registry(recovery(true, 5, Duration.ofMillis(1))));

        next.get(0).adopt(handedOver.get(0));
        previous.forEach(JMSListenerRegistry::shutdown);
        next.get(1).adopt(handedOver.get(1));
        for (JMSListenerRegistry registry : next) {
            registry.awaitChecks(Duration.ofSeconds(5));
        }
        broker.sessions.forEach(session -> session.broken = true);
        broker.reportError(SESSION_DIED);
        await(() -> broker.sessions.size() == 4);
        next.forEach(JMSListenerRegistry::shutdown);

        assertSame(application, broker.exceptionListener, "no exception listener of a registry is left");
    }

    @Test
    void anErrorThatReachesThePreviousRegistryAfterTheHandOverGoesToTheRegistryThatAdoptsTheListener() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry previous = registry(recovery(true, 5, Duration.ofMillis(1)));
        previous.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        // a callback the provider started before the hand-over
        ExceptionListener startedBefore = broker.exceptionListener;
        JMSListenerRegistry.HandedOver handedOver = previous.handOver(listener -> true);
        previous.shutdown();
        broker.sessions.get(0).broken = true;
        startedBefore.onException(SESSION_DIED);
        JMSListenerRegistry next = registry(recovery(true, 5, Duration.ofMillis(1)));

        next.adopt(handedOver);

        await(() -> broker.sessions.size() == 2 && broker.sessions.get(1).consumers.size() == 1);
        next.shutdown();
    }

    @Test
    void aListenerWhoseConnectionErrorsTheAdoptingRegistryCannotListenToIsCheckedOnAdoption() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry previous = registry(recovery(true, 5, Duration.ofMillis(1)));
        previous.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        JMSListenerRegistry.HandedOver handedOver = previous.handOver(listener -> true);
        previous.shutdown();
        broker.sessions.get(0).broken = true;
        broker.exceptionListenerSupported = false;
        JMSListenerRegistry next = registry(recovery(true, 5, Duration.ofMillis(1)));

        next.adopt(handedOver);

        await(() -> broker.sessions.size() == 2 && broker.sessions.get(1).consumers.size() == 1);
        next.shutdown();
    }

    @Test
    void anErrorWhoseCallbackOutlastsTheHandOverAndTheAdoptionIsNotLost() throws Exception {
        StubBroker broker = new StubBroker();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(true);
        // the exception listener of the application, which takes the whole hand-over to return the first time
        broker.exceptionListener = e -> {
            if (first.compareAndSet(true, false)) {
                entered.countDown();
                awaitLatch(release);
            }
        };
        JMSListenerRegistry previous = registry(recovery(true, 5, Duration.ofMillis(1)));
        previous.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        broker.sessions.get(0).broken = true;
        Thread provider = new Thread(() -> broker.reportError(SESSION_DIED));
        provider.start();
        assertTrue(entered.await(5, TimeUnit.SECONDS));

        JMSListenerRegistry.HandedOver handedOver = previous.handOver(listener -> true);
        previous.shutdown();
        JMSListenerRegistry next = registry(recovery(true, 5, Duration.ofMillis(1)));
        next.adopt(handedOver);
        release.countDown();
        provider.join(5000);

        // recreated, by the registry that adopted it or, if it recovered it in time, by the previous one, or by both
        await(() -> {
            StubSession last = broker.sessions.get(broker.sessions.size() - 1);
            return broker.sessions.size() >= 2 && !last.broken && !last.closed && last.consumers.size() == 1;
        });
        next.shutdown();
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void anErrorThatReachesThePreviousRegistryAfterTheAdoptionGoesToTheRegistryThatAdoptedTheListener() throws Exception {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry previous = registry(recovery(true, 5, Duration.ofMillis(1)));
        previous.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        // read by a callback of the provider before the hand-over, which calls it only once the adoption is done
        ExceptionListener readBefore = broker.exceptionListener;
        JMSListenerRegistry.HandedOver handedOver = previous.handOver(listener -> true);
        previous.shutdown();
        JMSListenerRegistry next = registry(recovery(true, 5, Duration.ofMillis(1)));
        next.adopt(handedOver);
        next.awaitChecks(Duration.ofSeconds(5));
        assertEquals(1, broker.sessions.size(), "no session was recreated on adoption");

        broker.sessions.get(0).broken = true;
        readBefore.onException(SESSION_DIED);

        await(() -> broker.sessions.size() == 2 && broker.sessions.get(1).consumers.size() == 1);
        next.shutdown();
    }

    @Test
    void anErrorThatReachesTheFirstRegistryAfterTwoHandOversGoesToTheRegistryThatHoldsTheListenerNow() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry first = registry(recovery(true, 5, Duration.ofMillis(1)));
        first.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        ExceptionListener readBefore = broker.exceptionListener;
        JMSListenerRegistry second = registry(recovery(true, 5, Duration.ofMillis(1)));
        second.adopt(first.handOver(listener -> true));
        first.shutdown();
        JMSListenerRegistry third = registry(recovery(true, 5, Duration.ofMillis(1)));
        third.adopt(second.handOver(listener -> true));
        second.shutdown();

        broker.sessions.get(0).broken = true;
        readBefore.onException(SESSION_DIED);

        await(() -> broker.sessions.size() == 2 && broker.sessions.get(1).consumers.size() == 1);
        third.shutdown();
    }

    @Test
    void aListenerHandedBackToTheRegistryItCameFromStillRecovers() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry first = registry(recovery(true, 5, Duration.ofMillis(1)));
        JMSListener orders = first.register(broker.connection, JMSDestinationType.QUEUE, "orders", false,
            Session.AUTO_ACKNOWLEDGE, message -> { }, null, true, Optional.empty(), null);
        first.register(broker.connection, JMSDestinationType.QUEUE, "invoices", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        ExceptionListener readBefore = broker.exceptionListener;
        JMSListenerRegistry second = registry(recovery(true, 5, Duration.ofMillis(1)));
        second.adopt(first.handOver(listener -> listener == orders));
        first.adopt(second.handOver(listener -> listener == orders));
        second.shutdown();

        broker.sessions.get(0).broken = true;
        // a late callback, and one the provider reports now, which a loop between the registries would never finish
        readBefore.onException(SESSION_DIED);
        broker.reportError(SESSION_DIED);

        await(() -> broker.sessions.size() == 3 && broker.sessions.get(2).consumers.size() == 1);
        first.shutdown();
    }

    @Test
    void aLateErrorReachesTheListenersHandedOverToAnotherRegistryAfterThem() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry first = registry(recovery(true, 5, Duration.ofMillis(1)));
        JMSListener orders = first.register(broker.connection, JMSDestinationType.QUEUE, "orders", false,
            Session.AUTO_ACKNOWLEDGE, message -> { }, null, true, Optional.empty(), null);
        JMSListener invoices = first.register(broker.connection, JMSDestinationType.QUEUE, "invoices", false,
            Session.AUTO_ACKNOWLEDGE, message -> { }, null, true, Optional.empty(), null);
        first.register(broker.connection, JMSDestinationType.QUEUE, "refunds", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        JMSListenerRegistry second = registry(recovery(true, 5, Duration.ofMillis(1)));
        second.adopt(first.handOver(listener -> listener == orders));
        // read by a callback of the provider before the second hand-over, which takes another listener elsewhere
        ExceptionListener readBefore = broker.exceptionListener;
        JMSListenerRegistry third = registry(recovery(true, 5, Duration.ofMillis(1)));
        third.adopt(first.handOver(listener -> listener == invoices));

        broker.sessions.get(1).broken = true;
        readBefore.onException(SESSION_DIED);

        await(() -> broker.sessions.size() == 4 && broker.sessions.get(3).consumers.size() == 1);
        List.of(first, second, third).forEach(JMSListenerRegistry::shutdown);
    }

    @Test
    void aLateErrorReachesTheListenersOfARegistryHandedOverBeforeTheOneInFrontOfIt() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry a = registry(recovery(true, 5, Duration.ofMillis(1)));
        a.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        JMSListenerRegistry b = registry(recovery(true, 5, Duration.ofMillis(1)));
        b.register(broker.connection, JMSDestinationType.QUEUE, "invoices", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        // the exception listener of b, in front of that of a, read by a callback of the provider before either hand-over
        ExceptionListener readBefore = broker.exceptionListener;
        JMSListenerRegistry nextA = registry(recovery(true, 5, Duration.ofMillis(1)));
        nextA.adopt(a.handOver(listener -> true));
        a.shutdown();
        JMSListenerRegistry nextB = registry(recovery(true, 5, Duration.ofMillis(1)));
        nextB.adopt(b.handOver(listener -> true));
        b.shutdown();

        broker.sessions.forEach(session -> session.broken = true);
        readBefore.onException(SESSION_DIED);

        await(() -> broker.sessions.size() == 4
            && broker.sessions.get(2).consumers.size() == 1 && broker.sessions.get(3).consumers.size() == 1);
        nextA.shutdown();
        nextB.shutdown();
    }

    @Test
    void aRegistryThatHandedItsListenersOnIsLetGoWhileTheRegistryThatHoldsThemNowGoesOnRecovering() throws Exception {
        StubBroker broker = new StubBroker();
        Map<String, Object> registries = new HashMap<>();
        WeakReference<JMSListenerRegistry> intermediate = handOverTwice(broker, registries);
        JMSListenerRegistry current = (JMSListenerRegistry) registries.get("current");

        awaitCollected(intermediate);

        broker.sessions.get(0).broken = true;
        broker.reportError(SESSION_DIED);
        await(() -> broker.sessions.size() == 2 && broker.sessions.get(1).consumers.size() == 1);
        current.shutdown();
    }

    /**
     * Waits for the referent to be collected, allocating to make the collector run, as it may not on a request alone.
     */
    private static void awaitCollected(WeakReference<?> reference) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (reference.get() != null && System.nanoTime() < deadline) {
            List<byte[]> pressure = new ArrayList<>();
            for (int i = 0; i < 16 && reference.get() != null; i++) {
                pressure.add(new byte[1 << 20]);
            }
            pressure.clear();
            System.gc();
            Thread.sleep(20);
        }
        assertNull(reference.get(), "the registry the listener was handed over from is collected");
    }

    /**
     * Hands a listener from a first registry to a second, and from the second to a third, as two reloads do.
     *
     * @return The second registry, weakly
     */
    private static WeakReference<JMSListenerRegistry> handOverTwice(StubBroker broker, Map<String, Object> registries) throws JMSException {
        JMSListenerRegistry first = registry(recovery(true, 5, Duration.ofMillis(1)));
        first.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        JMSListenerRegistry second = registry(recovery(true, 5, Duration.ofMillis(1)));
        second.adopt(first.handOver(listener -> true));
        first.shutdown();
        JMSListenerRegistry third = registry(recovery(true, 5, Duration.ofMillis(1)));
        third.adopt(second.handOver(listener -> true));
        second.shutdown();
        registries.put("current", third);
        return new WeakReference<>(second);
    }

    @Test
    void aLateErrorAfterAListenerWasHandedBackIsCheckedOnce() throws Exception {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry first = registry(recovery(true, 5, Duration.ofMillis(1)));
        JMSListener orders = first.register(broker.connection, JMSDestinationType.QUEUE, "orders", false,
            Session.AUTO_ACKNOWLEDGE, message -> { }, null, true, Optional.empty(), null);
        first.register(broker.connection, JMSDestinationType.QUEUE, "invoices", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        ExceptionListener readBefore = broker.exceptionListener;
        JMSListenerRegistry second = registry(recovery(true, 5, Duration.ofMillis(1)));
        second.adopt(first.handOver(listener -> listener == orders));
        first.adopt(second.handOver(listener -> listener == orders));
        second.shutdown();

        readBefore.onException(new JMSException("a rejected asynchronous send"));
        first.awaitChecks(Duration.ofSeconds(5));

        assertEquals(List.of("orders", "orders"), broker.sessions.get(0).queues, "its session was checked once");
        assertEquals(List.of("invoices", "invoices"), broker.sessions.get(1).queues);
        first.shutdown();
    }

    @Test
    void anErrorAfterAPartialHandOverIsCheckedOnceByTheRegistryThatAdoptedTheListener() throws Exception {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry previous = registry(recovery(true, 5, Duration.ofMillis(1)));
        JMSListener orders = previous.register(broker.connection, JMSDestinationType.QUEUE, "orders", false,
            Session.AUTO_ACKNOWLEDGE, message -> { }, null, true, Optional.empty(), null);
        previous.register(broker.connection, JMSDestinationType.QUEUE, "invoices", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        JMSListenerRegistry.HandedOver handedOver = previous.handOver(listener -> listener == orders);
        JMSListenerRegistry next = registry(recovery(true, 5, Duration.ofMillis(1)));
        next.adopt(handedOver);

        // the exception listener of the registry that adopted it, in front of that of the previous one, which still
        // has a listener on the connection
        broker.reportError(new JMSException("a rejected asynchronous send"));
        next.awaitChecks(Duration.ofSeconds(5));
        previous.awaitChecks(Duration.ofSeconds(5));

        assertEquals(List.of("orders", "orders"), broker.sessions.get(0).queues, "its session was checked once");
        assertEquals(List.of("invoices", "invoices"), broker.sessions.get(1).queues);
        next.shutdown();
        previous.shutdown();
    }

    @Test
    void anErrorReportedWhileTheSessionIsCheckedChecksItAgain() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry registry = registry(recovery(true, 5, Duration.ofMillis(1)));
        registry.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        StubSession session = broker.sessions.get(0);
        // the session fails, and the provider reports it, just after the check found it working
        session.onLookup = () -> {
            session.broken = true;
            broker.reportError(SESSION_DIED);
        };

        broker.reportError(new JMSException("a rejected asynchronous send"));

        await(() -> broker.sessions.size() == 2 && broker.sessions.get(1).consumers.size() == 1);
        registry.shutdown();
    }

    @Test
    void aRegistryThatShutDownStopsTheListenersItIsHandedAtOnce() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry previous = registry(recovery(true, 5, Duration.ofMillis(1)));
        previous.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        JMSListenerRegistry.HandedOver handedOver = previous.handOver(listener -> true);
        previous.shutdown();
        JMSListenerRegistry next = registry(recovery(true, 5, Duration.ofMillis(1)));
        next.shutdown();

        next.adopt(handedOver);

        assertTrue(broker.sessions.get(0).closed, "the listener is stopped rather than left to a registry that shut down");
    }

    @Test
    void theRetriesStopWhenTheRegistryShutsDown() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry registry = registry(recovery(true, 1, Duration.ofMillis(1)));
        registry.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);
        broker.sessions.get(0).broken = true;
        broker.failedSessions.set(Integer.MAX_VALUE);
        broker.reportError(SESSION_DIED);
        await(() -> broker.sessionAttempts.get() >= 3);

        registry.shutdown();
        int attempts = broker.sessionAttempts.get();
        sleep(Duration.ofMillis(50));

        assertTrue(broker.sessionAttempts.get() <= attempts + 1, "at most the attempt in progress completes");
    }

    @Test
    void aListenerWhoseLastAttemptFailedReportsItsSessionAsBroken() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry registry = registry(recovery(true, 1, Duration.ofHours(1)));
        JMSListener listener = registry.register(broker.connection, JMSDestinationType.QUEUE, "orders", false,
            Session.AUTO_ACKNOWLEDGE, message -> { }, null, true, Optional.empty(), null);
        StubSession failed = broker.sessions.get(0);
        failed.broken = true;
        broker.failedSessions.set(1);

        registry.recover(listener, SESSION_DIED, 1);

        assertEquals(1, broker.sessions.size(), "no session was created");
        assertTrue(failed.closed);
        assertTrue(listener.isSessionBroken(), "a listener without a consumer still needs its session recreated");
        registry.shutdown();
    }

    @Test
    void aSessionWhoseConsumerCannotBeCreatedIsClosedAndRetried() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry registry = registry(recovery(true, 1, Duration.ofMillis(1)));
        JMSListener listener = registry.register(broker.connection, JMSDestinationType.QUEUE, "orders", false,
            Session.AUTO_ACKNOWLEDGE, message -> { }, null, true, Optional.empty(), null);
        broker.sessions.get(0).broken = true;
        broker.failedConsumers.set(1);

        registry.recover(listener, SESSION_DIED, 1);

        await(() -> broker.sessions.size() == 3 && broker.sessions.get(2).consumers.size() == 1);
        assertTrue(broker.sessions.get(1).closed, "the session whose consumer failed is closed");
        registry.shutdown();
    }

    @Test
    void aDurableSubscriptionResumesOnTheSameSubscriptionAndConnection() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSConnectionPool pool = new JMSConnectionPool(broker.connectionFactory, 0, 1);
        JMSListenerRegistry registry = registry(recovery(true, 3, Duration.ofMillis(1)));
        JMSListener listener = registry.register(pool, JMSDestinationType.TOPIC, "prices", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), new JMSTopicSubscription("price-feed", true, false, null));
        broker.sessions.get(0).broken = true;

        registry.recover(listener, SESSION_DIED, 1);

        assertEquals(List.of("durable:price-feed", "durable:price-feed"), broker.subscriptions);
        assertEquals(1, broker.connections.size(), "the dedicated connection keeps its client ID");
        assertEquals(List.of("price-feed"), broker.clientIds);
        registry.shutdown();
    }

    @Test
    void aSharedSubscriptionResumesOnTheSameSubscription() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSConnectionPool pool = new JMSConnectionPool(broker.connectionFactory, 0, 1);
        JMSListenerRegistry registry = registry(recovery(true, 3, Duration.ofMillis(1)));
        List<JMSListener> listeners = registry.register(pool, JMSDestinationType.TOPIC, "prices", false,
            Session.AUTO_ACKNOWLEDGE, message -> { }, null, true, Optional.of("region = 'EU'"),
            new JMSTopicSubscription("price-feed", true, true, null), 2);
        broker.sessions.get(1).broken = true;

        registry.recover(listeners.get(0), SESSION_DIED, 1);
        registry.recover(listeners.get(1), SESSION_DIED, 1);

        assertEquals(List.of("shared-durable:price-feed:region = 'EU'", "shared-durable:price-feed:region = 'EU'",
            "shared-durable:price-feed:region = 'EU'"), broker.subscriptions);
        assertFalse(broker.sessions.get(0).closed);
        assertTrue(broker.sessions.get(1).closed);
        registry.shutdown();
    }

    @Test
    void aStoppedListenerIsNotRecreated() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry registry = registry(recovery(true, 3, Duration.ofMillis(1)));
        JMSListener listener = registry.register(broker.connection, JMSDestinationType.QUEUE, "orders", false,
            Session.AUTO_ACKNOWLEDGE, message -> { }, null, true, Optional.empty(), null);
        broker.sessions.get(0).broken = true;
        registry.shutdown();

        registry.recover(listener, SESSION_DIED, 1);

        assertNull(broker.exceptionListener);
        assertFalse(listener.isSessionBroken());
        assertFalse(listener.recreateSession());
        assertEquals(1, broker.sessions.size());
    }

    @Test
    void aListenerThatIsNotStartedDoesNotRecover() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry registry = registry(recovery(true, 3, Duration.ofMillis(1)));
        JMSListener listener = registry.register(broker.connection, JMSDestinationType.QUEUE, "orders", false,
            Session.AUTO_ACKNOWLEDGE, message -> { }, null, false, Optional.empty(), null);
        broker.sessions.get(0).broken = true;

        assertFalse(listener.isSessionBroken());
        registry.shutdown();
    }

    @Test
    void aListenerCreatedWithoutTheRegistryCannotRecreateItsSession() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListener listener = new JMSListener(broker.connection.createSession(false, Session.AUTO_ACKNOWLEDGE),
            message -> { }, JMSDestinationType.QUEUE, "orders", null, Optional.empty());
        listener.start();
        broker.sessions.get(0).broken = true;

        assertFalse(listener.isSessionBroken());
        assertFalse(listener.recreateSession());
        broker.sessions.get(0).broken = false;
        listener.stop();
    }

    @Test
    void recoveryCanBeDisabled() throws JMSException {
        StubBroker broker = new StubBroker();
        JMSListenerRegistry registry = registry(recovery(false, 3, Duration.ofMillis(1)));
        JMSListener listener = registry.register(broker.connection, JMSDestinationType.QUEUE, "orders", false,
            Session.AUTO_ACKNOWLEDGE, message -> { }, null, true, Optional.empty(), null);
        broker.sessions.get(0).broken = true;

        assertNull(broker.exceptionListener, "the registry does not listen for errors");
        assertFalse(listener.isSessionBroken());
        registry.shutdown();
    }

    @Test
    void aProviderThatDoesNotReportErrorsStillRegistersTheListener() throws JMSException {
        StubBroker broker = new StubBroker();
        broker.exceptionListenerSupported = false;
        JMSListenerRegistry registry = registry(recovery(true, 3, Duration.ofMillis(1)));

        registry.register(broker.connection, JMSDestinationType.QUEUE, "orders", false, Session.AUTO_ACKNOWLEDGE,
            message -> { }, null, true, Optional.empty(), null);

        assertEquals(1, broker.sessions.get(0).consumers.size());
        registry.shutdown();
    }

    @Test
    void theDelayDoublesAfterEachAttemptUpToTheMaximum() {
        JMSListenerRegistry registry = registry(recovery(true, 10, Duration.ofSeconds(1)));

        assertEquals(Duration.ofSeconds(1), registry.delay(1));
        assertEquals(Duration.ofSeconds(2), registry.delay(2));
        assertEquals(Duration.ofSeconds(4), registry.delay(3));
        assertEquals(Duration.ofSeconds(5), registry.delay(4));
        assertEquals(Duration.ofSeconds(5), registry.delay(30));
    }

    @Test
    void delaysThatAreNotPositiveOrOutOfOrderAreRejected() {
        assertInvalid(recovery(true, 3, Duration.ZERO), "initial-delay must be positive");
        assertInvalid(recovery(true, 3, Duration.ofSeconds(-1)), "initial-delay must be positive");
        assertInvalid(recovery(true, 3, Duration.ofSeconds(2), Duration.ofSeconds(1)), "max-delay must not be shorter");
        assertInvalid(recovery(true, 3, Duration.ofSeconds(1), Duration.ZERO), "max-delay must not be shorter");
        assertInvalid(recovery(true, 0, Duration.ofSeconds(1)), "warn-attempts must be at least 1");
    }

    @Test
    void anInvalidConfiguredDelayFailsTheRegistry() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.jms.listener-recovery.max-delay", "0s"))) {
            Exception e = assertThrows(Exception.class, () -> context.getBean(JMSListenerRegistry.class));

            assertTrue(messages(e).contains("max-delay must not be shorter"), messages(e));
        }
    }

    @Test
    void theRecoveryIsConfigurable() {
        try (ApplicationContext context = ApplicationContext.run(Map.of(
            "micronaut.jms.listener-recovery.warn-attempts", "4",
            "micronaut.jms.listener-recovery.initial-delay", "250ms"))) {
            JMSListenerRecoveryConfiguration configuration = context.getBean(JMSListenerRecoveryConfiguration.class);

            assertTrue(configuration.isEnabled());
            assertEquals(4, configuration.getWarnAttempts());
            assertEquals(Duration.ofMillis(250), configuration.getInitialDelay());
            assertEquals(Duration.ofMinutes(1), configuration.getMaxDelay());
            assertEquals(Duration.ofMillis(500), context.getBean(JMSListenerRegistry.class).delay(2));
        }
    }

    @Test
    void theDefaultRecoveryConfigurationMatchesTheConfigurationDefaults() {
        JMSListenerRegistry registry = registry(JMSListenerRegistry.DEFAULT_RECOVERY);

        assertTrue(JMSListenerRegistry.DEFAULT_RECOVERY.isEnabled());
        assertEquals(10, JMSListenerRegistry.DEFAULT_RECOVERY.getWarnAttempts());

        assertEquals(Duration.ofSeconds(1), registry.delay(1));
        assertEquals(Duration.ofMinutes(1), registry.delay(10));
    }

    private static JMSListenerRegistry registry(JMSListenerRecoveryConfiguration configuration) {
        return new JMSListenerRegistry(List.of(), List.of(), List.of(), configuration);
    }

    private static void assertInvalid(JMSListenerRecoveryConfiguration configuration, String message) {
        ConfigurationException e = assertThrows(ConfigurationException.class, () -> registry(configuration));
        assertTrue(e.getMessage().contains(message), e.getMessage());
    }

    private static String messages(Throwable e) {
        StringBuilder messages = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) {
            messages.append(t.getMessage()).append('\n');
        }
        return messages.toString();
    }

    private static JMSListenerRecoveryConfiguration recovery(boolean enabled, int warnAttempts, Duration initialDelay) {
        return recovery(enabled, warnAttempts, initialDelay, initialDelay.multipliedBy(5));
    }

    private static JMSListenerRecoveryConfiguration recovery(boolean enabled, int warnAttempts, Duration initialDelay,
                                                             Duration maxDelay) {
        return new JMSListenerRecoveryConfiguration() {
            @Override
            public boolean isEnabled() {
                return enabled;
            }

            @Override
            public int getWarnAttempts() {
                return warnAttempts;
            }

            @Override
            public Duration getInitialDelay() {
                return initialDelay;
            }

            @Override
            public Duration getMaxDelay() {
                return maxDelay;
            }
        };
    }

    private static void await(BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("timed out");
            }
            sleep(Duration.ofMillis(5));
        }
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static Message message() {
        return stub(Message.class, (name, args) -> null);
    }

    /**
     * A broker of stubs whose sessions fail their destination lookups once they are broken, like an Oracle AQ session
     * whose database session was disconnected.
     */
    static class StubBroker {

        final List<Connection> connections = new CopyOnWriteArrayList<>();
        final List<StubSession> sessions = new CopyOnWriteArrayList<>();
        final List<String> subscriptions = new CopyOnWriteArrayList<>();
        final List<String> clientIds = new CopyOnWriteArrayList<>();
        final AtomicInteger sessionAttempts = new AtomicInteger();
        final AtomicInteger failedSessions = new AtomicInteger();
        final AtomicInteger failedConsumers = new AtomicInteger();
        final Connection connection;
        final ConnectionFactory connectionFactory;
        volatile ExceptionListener exceptionListener;
        volatile boolean exceptionListenerSupported = true;

        StubBroker() {
            connection = stub(Connection.class, (name, args) -> switch (name) {
                case "createSession" -> createSession();
                case "getExceptionListener" -> exceptionListener();
                case "setExceptionListener" -> {
                    exceptionListener();
                    exceptionListener = (ExceptionListener) args[0];
                    yield null;
                }
                case "setClientID" -> {
                    clientIds.add((String) args[0]);
                    yield null;
                }
                default -> null;
            });
            connectionFactory = stub(ConnectionFactory.class, (name, args) -> {
                if ("createConnection".equals(name)) {
                    connections.add(connection);
                    return connection;
                }
                return null;
            });
        }

        private ExceptionListener exceptionListener() throws JMSException {
            if (!exceptionListenerSupported) {
                throw new JMSException("not supported");
            }
            return exceptionListener;
        }

        void reportError(JMSException error) {
            exceptionListener.onException(error);
        }

        private Session createSession() throws JMSException {
            sessionAttempts.incrementAndGet();
            if (failedSessions.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                throw new JMSException("ORA-03113: end-of-file on communication channel");
            }
            StubSession session = new StubSession(this);
            sessions.add(session);
            return session.session;
        }
    }

    static class StubSession {

        final List<String> queues = new CopyOnWriteArrayList<>();
        final List<StubConsumer> consumers = new CopyOnWriteArrayList<>();
        final Session session;
        volatile boolean broken;
        volatile boolean closed;
        /**
         * Runs once, as the next lookup of a destination succeeds.
         */
        volatile Runnable onLookup;

        StubSession(StubBroker broker) {
            session = stub(Session.class, (name, args) -> switch (name) {
                case "createQueue" -> {
                    lookup();
                    queues.add((String) args[0]);
                    yield stub(jakarta.jms.Queue.class, (n, a) -> null);
                }
                case "createTopic" -> {
                    lookup();
                    yield stub(jakarta.jms.Topic.class, (n, a) -> null);
                }
                case "createConsumer" -> consumer(broker);
                case "createDurableSubscriber" -> {
                    broker.subscriptions.add("durable:" + args[1]);
                    yield consumer(broker);
                }
                case "createSharedDurableConsumer" -> {
                    broker.subscriptions.add("shared-durable:" + args[1] + ":" + args[2]);
                    yield consumer(broker);
                }
                case "close" -> {
                    closed = true;
                    if (broken) {
                        throw new JMSException("JMS-112: Connection is invalid");
                    }
                    yield null;
                }
                default -> null;
            });
        }

        private void lookup() throws JMSException {
            if (broken || closed) {
                throw new JMSException("ORA-03113: end-of-file on communication channel");
            }
            Runnable hook = onLookup;
            if (hook != null) {
                onLookup = null;
                hook.run();
            }
        }

        private MessageConsumer consumer(StubBroker broker) throws JMSException {
            if (broker.failedConsumers.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
                throw new JMSException("consumer failed");
            }
            StubConsumer consumer = new StubConsumer();
            consumers.add(consumer);
            return consumer.consumer;
        }
    }

    static class StubConsumer {

        final MessageConsumer consumer;
        volatile MessageListener listener;
        volatile boolean closed;

        StubConsumer() {
            // a topic subscriber, which a durable subscription returns, is also a plain consumer
            consumer = stub(TopicSubscriber.class, (name, args) -> {
                switch (name) {
                    case "setMessageListener" -> listener = (MessageListener) args[0];
                    case "close" -> closed = true;
                    default -> {
                        // nothing to stub
                    }
                }
                return null;
            });
        }

        void deliver(Message message) {
            listener.onMessage(message);
        }
    }

    private static <T> T stub(Class<T> type, Answer answer) {
        Object stub = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            Object result = switch (method.getName()) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> type.getSimpleName() + " stub";
                default -> answer.answer(method.getName(), args);
            };
            if (result == null && method.getReturnType().isPrimitive()) {
                return defaultValue(method.getReturnType());
            }
            return result;
        });
        return type.cast(stub);
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == void.class) {
            return null;
        }
        if (type == long.class) {
            return 0L;
        }
        return 0;
    }

    @FunctionalInterface
    private interface Answer {
        Object answer(String method, Object[] args) throws JMSException;
    }
}

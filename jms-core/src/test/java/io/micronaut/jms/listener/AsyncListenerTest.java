package io.micronaut.jms.listener;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.jms.annotations.JMSListener;
import io.micronaut.jms.annotations.Queue;
import io.micronaut.jms.pool.JMSConnectionPool;
import io.micronaut.messaging.annotation.MessageBody;
import io.micronaut.messaging.exceptions.MessageListenerException;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import jakarta.jms.Connection;
import jakarta.jms.ConnectionFactory;
import jakarta.jms.Message;
import jakarta.jms.MessageConsumer;
import jakarta.jms.MessageListener;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsyncListenerTest {

    private ApplicationContext context;
    private StubBroker broker;
    private AsyncListener listener;
    private RecordingHandler handler;

    @BeforeEach
    void start() {
        context = ApplicationContext.run(Map.of("spec.name", "AsyncListenerTest"));
        broker = context.getBean(StubBroker.class);
        listener = context.getBean(AsyncListener.class);
        handler = context.getBean(RecordingHandler.class);
    }

    @AfterEach
    void stop() {
        context.close();
    }

    @Test
    void theSuccessHandlersAreCalledOnTheDeliveryThreadOnceTheStageIsComplete() throws InterruptedException {
        Thread delivery = deliver("plain");

        assertTrue(listener.called.await(10, TimeUnit.SECONDS));
        waitUntilWaiting(delivery);
        assertEquals(List.of(), handler.successes);

        listener.stage.complete(null);
        delivery.join(10_000);

        assertEquals(List.of(delivery), handler.successes);
        assertEquals(List.of(), handler.errors);
    }

    @Test
    void aListenerWithASessionIsWaitedForToo() throws InterruptedException {
        Thread delivery = deliver("session");

        assertTrue(listener.called.await(10, TimeUnit.SECONDS));
        waitUntilWaiting(delivery);
        assertEquals(List.of(), handler.successes);

        listener.stage.complete(null);
        delivery.join(10_000);

        assertEquals(List.of(delivery), handler.successes);
    }

    @Test
    void theErrorHandlersReceiveTheExceptionOfAStageThatFails() {
        IOException failure = new IOException("failed");
        listener.stage.completeExceptionally(failure);

        broker.deliver("plain");

        assertEquals(1, handler.errors.size());
        assertSame(failure, handler.errors.get(0));
        assertEquals(List.of(), handler.successes);
    }

    @Test
    void anInterruptedWaitIsAnErrorAndKeepsTheThreadInterrupted() throws InterruptedException {
        AtomicBoolean interrupted = new AtomicBoolean();
        Thread delivery = Thread.ofPlatform().start(() -> {
            broker.deliver("plain");
            interrupted.set(Thread.currentThread().isInterrupted());
        });
        try {
            assertTrue(listener.called.await(10, TimeUnit.SECONDS));

            delivery.interrupt();

            assertTrue(delivery.join(Duration.ofSeconds(10)));
            assertTrue(interrupted.get());
            assertEquals(1, handler.errors.size());
            assertInstanceOf(MessageListenerException.class, handler.errors.get(0));
            assertEquals(List.of(), handler.successes);
        } finally {
            listener.stage.complete(null);
        }
    }

    private Thread deliver(String queue) {
        return Thread.ofPlatform().start(() -> broker.deliver(queue));
    }

    private static void waitUntilWaiting(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (thread.getState() != Thread.State.WAITING && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertEquals(Thread.State.WAITING, thread.getState());
    }

    @JMSListener("stub")
    @Requires(property = "spec.name", value = "AsyncListenerTest")
    static class AsyncListener {

        final CountDownLatch called = new CountDownLatch(1);
        final CompletableFuture<Void> stage = new CompletableFuture<>();

        @Queue(value = "plain", successHandlers = RecordingHandler.class, errorHandlers = RecordingHandler.class)
        CompletionStage<Void> receive(@MessageBody String body) {
            called.countDown();
            return stage;
        }

        @Queue(value = "session", successHandlers = RecordingHandler.class, errorHandlers = RecordingHandler.class)
        CompletableFuture<Void> receive(@MessageBody String body, Session session) {
            called.countDown();
            return stage;
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = "AsyncListenerTest")
    static class RecordingHandler implements JMSListenerSuccessHandler, JMSListenerErrorHandler {

        final List<Thread> successes = new CopyOnWriteArrayList<>();
        final List<Throwable> errors = new CopyOnWriteArrayList<>();

        @Override
        public void handle(Session session, Message message) {
            successes.add(Thread.currentThread());
        }

        @Override
        public void handle(Session session, Message message, Throwable ex) {
            errors.add(ex);
        }
    }

    /**
     * A broker of stubs, which keeps the message listener of each queue.
     */
    @Singleton
    @Requires(property = "spec.name", value = "AsyncListenerTest")
    static class StubBroker {

        final Map<String, MessageListener> listeners = new ConcurrentHashMap<>();
        final ConnectionFactory connectionFactory;

        StubBroker() {
            Connection connection = stub(Connection.class, (name, args) -> "createSession".equals(name) ? session() : null);
            connectionFactory = stub(ConnectionFactory.class, (name, args) -> "createConnection".equals(name) ? connection : null);
        }

        void deliver(String queue) {
            listeners.get(queue).onMessage(stub(TextMessage.class, (name, args) -> switch (name) {
                case "getText", "getBody" -> "body";
                case "isBodyAssignableTo" -> true;
                default -> null;
            }));
        }

        private Session session() {
            return stub(Session.class, (name, args) -> switch (name) {
                case "createQueue" -> stub(jakarta.jms.Queue.class, (method, none) -> "getQueueName".equals(method) ? args[0] : null);
                case "createConsumer" -> consumer(((jakarta.jms.Queue) args[0]).getQueueName());
                default -> null;
            });
        }

        private MessageConsumer consumer(String queue) {
            return stub(MessageConsumer.class, (name, args) -> {
                if ("setMessageListener".equals(name)) {
                    listeners.put(queue, (MessageListener) args[0]);
                }
                return null;
            });
        }
    }

    @Factory
    @Requires(property = "spec.name", value = "AsyncListenerTest")
    static class StubPoolFactory {

        @Singleton
        @Named("stub")
        JMSConnectionPool stubPool(StubBroker broker) {
            return new JMSConnectionPool(broker.connectionFactory, 0, 5);
        }
    }

    private static <T> T stub(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            Object result = switch (method.getName()) {
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> type.getSimpleName() + " stub";
                default -> answer.answer(method.getName(), args);
            };
            if (result != null || !method.getReturnType().isPrimitive() || method.getReturnType() == void.class) {
                return result;
            }
            return method.getReturnType() == boolean.class ? (Object) false : method.getReturnType() == long.class ? (Object) 0L : (Object) 0;
        }));
    }

    @FunctionalInterface
    private interface Answer {
        Object answer(String method, Object[] args) throws Exception;
    }
}

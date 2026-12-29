/*
 * Copyright 2017-2026 original authors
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
package io.micronaut.jms.dev;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.DefaultBeanContext;
import io.micronaut.context.RuntimeBeanDefinition;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.context.reload.ClassChange;
import io.micronaut.context.reload.ClassChangeEvent;
import io.micronaut.context.reload.ReloadStrategy;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.qualifiers.Qualifiers;
import io.micronaut.jms.annotations.JMSListener;
import io.micronaut.jms.annotations.JMSProducer;
import io.micronaut.jms.annotations.Queue;
import io.micronaut.jms.bind.JMSArgumentBinderRegistry;
import io.micronaut.jms.configuration.JMSQueueListenerMethodProcessor;
import io.micronaut.jms.listener.GlobalJMSListenerErrorHandler;
import io.micronaut.jms.listener.GlobalJMSListenerSuccessHandler;
import io.micronaut.jms.listener.JMSListenerRegistry;
import io.micronaut.jms.model.JMSDestinationType;
import io.micronaut.jms.observation.JMSMessageObserver;
import io.micronaut.jms.observation.JMSObservation;
import io.micronaut.jms.pool.JMSConnectionPool;
import io.micronaut.jms.serdes.DefaultSerializerDeserializer;
import io.micronaut.jms.serdes.Deserializer;
import io.micronaut.jms.serdes.Serializer;
import io.micronaut.messaging.annotation.MessageBody;
import jakarta.inject.Named;
import jakarta.inject.Singleton;
import jakarta.jms.Connection;
import jakarta.jms.Message;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static io.micronaut.jms.activemq.artemis.configuration.ActiveMqArtemisConfiguration.CONNECTION_FACTORY_BEAN_NAME;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The development reloader against a broker: what each change recreates, and that the listeners consume again,
 * exactly once, on top of the new beans. Outside development mode the same beans and the same events change nothing.
 */
class JMSReloaderTest {

    static final String QUEUE = "dev-reload";
    static final String MANUAL_QUEUE = "dev-reload-manual";
    static final String DESERIALIZED_QUEUE = "dev-reload-deserialized";
    static final String LATE_QUEUE = "dev-reload-late";
    private static final String SPEC = "JMSReloaderTest";
    /**
     * Enables the listeners and the deserializer that only some tests need, each of which takes a pooled connection.
     */
    private static final String EXTRA = "jms-reloader-test.extra";
    /**
     * A context with none of the beans of the spec, so that no listener method needs a processor at startup.
     */
    private static final String EMPTY_SPEC = "JMSReloaderTest-empty";
    /**
     * Never set: the listener of that spec is registered while the context runs.
     */
    private static final String LATE_SPEC = "JMSReloaderTest-late";
    private static final String RELOADER = "io.micronaut.jms.configuration.DevelopmentJMSReloader";

    private ApplicationContext context;

    @AfterEach
    void stop() {
        if (context != null) {
            context.close();
        }
    }

    @Test
    void anInPlaceChangeOfAListenerClassRestartsTheListenersOnANewListenerAndARestartOrAnUnrelatedChangeDoesNot() throws Exception {
        devContext(true);
        JMSListenerRegistry registry = context.getBean(JMSListenerRegistry.class);
        ReloadListener listener = context.getBean(ReloadListener.class);
        assertTrue(context.containsBean(reloader()), "the reloader exists in development mode");
        sendAndAwait(listener, "one");

        // the application restarts: the new context starts its own listeners
        context.publishEvent(classChange(Set.of(ReloadListener.class.getClassLoader()), List.of(), ReloadStrategy.RESTART));
        assertSame(registry, context.getBean(JMSListenerRegistry.class));

        // a class that is not a listener is redefined in place
        context.publishEvent(classChange(Set.of(), List.of(new ClassChange(JMSReloaderTest.class.getName(), ClassChange.Kind.MODIFIED)), ReloadStrategy.RELOAD));
        assertSame(registry, context.getBean(JMSListenerRegistry.class));
        assertSame(listener, context.getBean(ReloadListener.class));

        // the listener class is redefined in place
        context.publishEvent(classChange(Set.of(), List.of(new ClassChange(ReloadListener.class.getName(), ClassChange.Kind.MODIFIED)), ReloadStrategy.RELOAD));
        ReloadListener recreated = context.getBean(ReloadListener.class);
        assertNotSame(registry, context.getBean(JMSListenerRegistry.class));
        assertNotSame(listener, recreated);

        // every message reaches the new listener: no consumer of the previous one is left on the queue
        for (int i = 0; i < 4; i++) {
            sendAndAwait(recreated, "two-" + i);
        }
        assertEquals(List.of("one"), listener.received);
    }

    @Test
    void repeatedInPlaceRestartsReturnTheListenerConnectionsToThePool() throws Exception {
        // a pool of two connections: one for the listener, one for the producer. A restart that kept the connection
        // of the stopped listener would exhaust it on the second restart
        devContext(true, Map.of("micronaut.jms.max-pool-size", "2"));
        JMSConnectionPool pool = context.getBean(JMSConnectionPool.class);
        sendAndAwait(context.getBean(ReloadListener.class), "zero");
        for (int i = 0; i < 4; i++) {
            context.publishEvent(classChange(Set.of(), List.of(new ClassChange(ReloadListener.class.getName(), ClassChange.Kind.MODIFIED)), ReloadStrategy.RELOAD));
            sendAndAwait(context.getBean(ReloadListener.class), "restart-" + i);
        }
        assertSame(pool, context.getBean(JMSConnectionPool.class), "the pool is kept: only the listeners restart");
    }

    @Test
    void aSerializerChangeOrARetiredClassloaderRecreatesTheSerializerAndBinderRegistryAndRestartsTheListeners() throws Exception {
        devContext(true);
        DefaultSerializerDeserializer serDes = context.getBean(DefaultSerializerDeserializer.class);
        JMSArgumentBinderRegistry binders = context.getBean(JMSArgumentBinderRegistry.class);
        JMSListenerRegistry registry = context.getBean(JMSListenerRegistry.class);
        ReloadListener listener = context.getBean(ReloadListener.class);

        context.publishEvent(classChange(Set.of(), List.of(new ClassChange(UpperCaseSerializer.class.getName(), ClassChange.Kind.MODIFIED)), ReloadStrategy.RELOAD));
        assertNotSame(serDes, context.getBean(DefaultSerializerDeserializer.class));
        assertNotSame(binders, context.getBean(JMSArgumentBinderRegistry.class));
        assertNotSame(registry, context.getBean(JMSListenerRegistry.class));
        assertSame(listener, context.getBean(ReloadListener.class), "the listener bean is unchanged");
        sendAndAwait(listener, "one");

        binders = context.getBean(JMSArgumentBinderRegistry.class);
        context.publishEvent(classChange(Set.of(ReloadListener.class.getClassLoader()), List.of(), ReloadStrategy.RELOAD));
        assertNotSame(binders, context.getBean(JMSArgumentBinderRegistry.class));
        sendAndAwait(listener, "two");
        assertEquals(List.of("one", "two"), listener.received);
    }

    @Test
    void anInPlaceChangeOfAFactoryThatProducesASerializerRecreatesItAndTheRegistries() throws Exception {
        devContext(true);
        JMSArgumentBinderRegistry binders = context.getBean(JMSArgumentBinderRegistry.class);
        Serializer produced = context.getBean(Serializer.class, Qualifiers.byName("factory"));
        context.publishEvent(classChange(Set.of(), List.of(new ClassChange(SerializerFactory.class.getName(), ClassChange.Kind.MODIFIED)), ReloadStrategy.RELOAD));
        assertNotSame(binders, context.getBean(JMSArgumentBinderRegistry.class));
        assertNotSame(produced, context.getBean(Serializer.class, Qualifiers.byName("factory")), "the factory method produces it again");
        sendAndAwait(context.getBean(ReloadListener.class), "one");
    }

    @Test
    void anInPlaceChangeOfAFactoryWhoseProductWasNeverCreatedRestartsNothing() throws Exception {
        devContext(true);
        JMSListenerRegistry registry = context.getBean(JMSListenerRegistry.class);
        // nothing was built from the serializer the factory produces, so nothing is stale; nor is the condition of
        // any definition evaluated to find it
        context.publishEvent(classChange(Set.of(), List.of(new ClassChange(SerializerFactory.class.getName(), ClassChange.Kind.MODIFIED)), ReloadStrategy.RELOAD));
        assertSame(registry, context.getBean(JMSListenerRegistry.class));
        sendAndAwait(context.getBean(ReloadListener.class), "one");
    }

    @Test
    void anInPlaceChangeOfAFactoryThatProducesADeserializerRecreatesItsProductForTheListeners() throws Exception {
        DeserializerFactory.prefix = "first";
        try {
            devContext(true, Map.of(EXTRA, "true"));
            DeserializingListener listener = context.getBean(DeserializingListener.class);
            context.getBean(ReloadProducer.class).sendDeserialized("one");
            awaitTrue("the listener receives one", () -> listener.received.contains("first one"));

            // what the new code of the factory method produces
            DeserializerFactory.prefix = "second";
            context.publishEvent(classChange(Set.of(), List.of(new ClassChange(DeserializerFactory.class.getName(), ClassChange.Kind.MODIFIED)), ReloadStrategy.RELOAD));

            DeserializingListener current = context.getBean(DeserializingListener.class);
            context.getBean(ReloadProducer.class).sendDeserialized("two");
            awaitTrue("the listener receives two decoded by the new deserializer", () -> current.received.contains("second two"));
            assertFalse(current.received.contains("first two"), current.received.toString());
        } finally {
            DeserializerFactory.prefix = "first";
        }
    }

    @Test
    void aConsumerRegisteredThroughTheRegistryKeepsConsumingAcrossAnInPlaceRestart() throws Exception {
        devContext(true);
        JMSListenerRegistry registry = context.getBean(JMSListenerRegistry.class);
        List<String> manual = new CopyOnWriteArrayList<>();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            registry.register(context.getBean(JMSConnectionPool.class), JMSDestinationType.QUEUE, MANUAL_QUEUE, false,
                Session.AUTO_ACKNOWLEDGE, message -> manual.add(text(message)), executor, true, Optional.empty(), null);
            context.getBean(ReloadProducer.class).sendManual("one");
            awaitTrue("the manual consumer receives one", () -> manual.contains("one"));

            // an annotated listener changes in place, which recreates the registry
            context.publishEvent(classChange(Set.of(), List.of(new ClassChange(ReloadListener.class.getName(), ClassChange.Kind.MODIFIED)), ReloadStrategy.RELOAD));
            assertNotSame(registry, context.getBean(JMSListenerRegistry.class));

            for (int i = 0; i < 4; i++) {
                String value = "two-" + i;
                context.getBean(ReloadProducer.class).sendManual(value);
                awaitTrue("the manual consumer receives " + value, () -> manual.contains(value));
            }
            sendAndAwait(context.getBean(ReloadListener.class), "three");
        } finally {
            context.close();
            context = null;
            executor.shutdownNow();
        }
    }

    @Test
    void theFirstListenerRegisteredInAContextThatStartedWithoutListenersReceives() throws Exception {
        devContext(true, Map.of("spec.name", EMPTY_SPEC));
        assertTrue(context.getActiveBeanRegistrations(JMSQueueListenerMethodProcessor.class).isEmpty(),
            "no listener method needed the queue processor at startup");
        LateListener late = new LateListener();
        context.registerSingleton(late);

        // the launcher registers the definition of the new listener
        ((DefaultBeanContext) context).notifyDefinitionChange(List.of(), List.of(lateListenerDefinition()));
        sendTo(LATE_QUEUE, "one");
        awaitTrue("the late listener receives one", () -> late.received.contains("one"));

        // the listener restarts on a change in place, and is given to the new processor again
        context.publishEvent(classChange(Set.of(), List.of(new ClassChange(LateListener.class.getName(), ClassChange.Kind.MODIFIED)), ReloadStrategy.RELOAD));
        sendTo(LATE_QUEUE, "two");
        awaitTrue("the late listener receives two", () -> late.received.contains("two"));
        assertEquals(List.of("one", "two"), late.received);
    }

    @Test
    void anObserverRegisteredWhileRunningObservesTheNextMessage() throws Exception {
        devContext(true);
        JMSListenerRegistry registry = context.getBean(JMSListenerRegistry.class);
        RecordingObserver observer = new RecordingObserver();

        context.registerBeanDefinition(RuntimeBeanDefinition.of(observer));

        assertNotSame(registry, context.getBean(JMSListenerRegistry.class), "the registry gives the listeners its observers");
        sendAndAwait(context.getBean(ReloadListener.class), "one");
        awaitTrue("the observer sees the message consumed", () -> observer.consumed.contains(QUEUE));
    }

    @Test
    void anObserverRegisteredWhileOnlyConsumersRegisteredThroughTheRegistryRunRefreshesTheRegistry() throws Exception {
        devContext(true, Map.of("spec.name", EMPTY_SPEC));
        JMSListenerRegistry registry = context.getBean(JMSListenerRegistry.class);
        JMSConnectionPool pool = context.getBean(JMSConnectionPool.class);
        List<String> manual = new CopyOnWriteArrayList<>();
        List<String> later = new CopyOnWriteArrayList<>();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            registry.register(pool, JMSDestinationType.QUEUE, MANUAL_QUEUE, false, Session.AUTO_ACKNOWLEDGE,
                message -> manual.add(text(message)), executor, true, Optional.empty(), null);
            assertTrue(context.getActiveBeanRegistrations(JMSQueueListenerMethodProcessor.class).isEmpty(), "no processor runs");
            RecordingObserver observer = new RecordingObserver();

            context.registerBeanDefinition(RuntimeBeanDefinition.of(observer));

            JMSListenerRegistry current = context.getBean(JMSListenerRegistry.class);
            assertNotSame(registry, current, "the registry is recreated with the new observer");
            sendTo(MANUAL_QUEUE, "one");
            awaitTrue("the consumer handed over keeps receiving", () -> manual.contains("one"));
            current.register(pool, JMSDestinationType.QUEUE, LATE_QUEUE, false, Session.AUTO_ACKNOWLEDGE,
                message -> later.add(text(message)), executor, true, Optional.empty(), null);
            sendTo(LATE_QUEUE, "two");
            awaitTrue("a consumer registered afterwards receives", () -> later.contains("two"));
            awaitTrue("the new observer sees what it consumes", () -> observer.consumed.contains(LATE_QUEUE));
        } finally {
            context.close();
            context = null;
            executor.shutdownNow();
        }
    }

    @Test
    void anInPlaceRestartShutsDownTheExecutorThatTheProcessorCreatedForAListener() throws Exception {
        devContext(true);
        JMSQueueListenerMethodProcessor processor = context.getBean(JMSQueueListenerMethodProcessor.class);
        // the executor the deprecated concurrency option of a listener makes the processor create
        Method getExecutorService = JMSQueueListenerMethodProcessor.class.getDeclaredMethod("getExecutorService", AnnotationValue.class);
        getExecutorService.setAccessible(true);
        ExecutorService created = (ExecutorService) getExecutorService.invoke(processor,
            AnnotationValue.builder(Queue.class).member("concurrency", "1-2").build());
        created.submit(() -> { }).get();

        context.publishEvent(classChange(Set.of(), List.of(new ClassChange(ReloadListener.class.getName(), ClassChange.Kind.MODIFIED)), ReloadStrategy.RELOAD));

        assertNotSame(processor, context.getBean(JMSQueueListenerMethodProcessor.class));
        assertTrue(created.awaitTermination(10, TimeUnit.SECONDS), "the executor of the previous processor is shut down");
        sendAndAwait(context.getBean(ReloadListener.class), "one");
    }

    @Test
    void aListenerDefinitionRegisteredWhileRunningRestartsTheListeners() throws Exception {
        devContext(true);
        JMSListenerRegistry registry = context.getBean(JMSListenerRegistry.class);
        BeanDefinition<ReloadListener> definition = context.getBeanDefinition(ReloadListener.class);

        // the launcher swaps the definition of the listener for another of the same class
        ((DefaultBeanContext) context).notifyDefinitionChange(List.of(definition), List.of(definition));

        assertNotSame(registry, context.getBean(JMSListenerRegistry.class));
        ReloadListener listener = context.getBean(ReloadListener.class);
        for (int i = 0; i < 4; i++) {
            sendAndAwait(listener, "one-" + i);
        }
    }

    @Test
    void aDefinitionOfABeanThatIsBothAnErrorAndASuccessHandlerRestartsTheListenersOnce() throws Exception {
        devContext(true);
        BeanDefinition<BothHandlers> definition = context.getBeanDefinition(BothHandlers.class);
        int created = RegistryCreations.COUNT.get();
        Object processor = context.getBean(JMSQueueListenerMethodProcessor.class);

        ((DefaultBeanContext) context).notifyDefinitionChange(List.of(definition), List.of(definition));

        assertEquals(created + 1, RegistryCreations.COUNT.get(), "the registry of listeners was created again exactly once");
        assertNotSame(processor, context.getBean(JMSQueueListenerMethodProcessor.class));
        sendAndAwait(context.getBean(ReloadListener.class), "one");
    }

    @Test
    void aContextThatDoesNotTrackBeanDependenciesKeepsTheListenersRunning() throws Exception {
        devContext(false);
        JMSListenerRegistry registry = context.getBean(JMSListenerRegistry.class);
        ReloadListener listener = context.getBean(ReloadListener.class);
        assertTrue(context.containsBean(reloader()));

        context.publishEvent(classChange(Set.of(), List.of(new ClassChange(ReloadListener.class.getName(), ClassChange.Kind.MODIFIED)), ReloadStrategy.RELOAD));

        assertSame(registry, context.getBean(JMSListenerRegistry.class));
        assertSame(listener, context.getBean(ReloadListener.class));
        sendAndAwait(listener, "one");
    }

    @Test
    void outsideDevelopmentModeThereIsNoReloaderAndTheSameBeansKeepTheirListenersThroughClassChanges() throws Exception {
        context = ApplicationContext.builder()
            .properties(properties(Map.of()))
            .start();
        assertFalse(context.containsBean(reloader()));
        JMSListenerRegistry registry = context.getBean(JMSListenerRegistry.class);
        DefaultSerializerDeserializer serDes = context.getBean(DefaultSerializerDeserializer.class);
        ReloadListener listener = context.getBean(ReloadListener.class);

        context.publishEvent(classChange(Set.of(ReloadListener.class.getClassLoader()),
            List.of(new ClassChange(ReloadListener.class.getName(), ClassChange.Kind.MODIFIED)), ReloadStrategy.RELOAD));

        assertSame(registry, context.getBean(JMSListenerRegistry.class));
        assertSame(serDes, context.getBean(DefaultSerializerDeserializer.class));
        assertSame(listener, context.getBean(ReloadListener.class));
        sendAndAwait(listener, "one");
        assertEquals(List.of("one"), listener.received);
    }

    @Test
    void aPoolSizeBelowOneIsRejectedByTheConfigurationProperties() {
        Map<String, Object> properties = properties(Map.of("micronaut.jms.max-pool-size", "0"));
        Throwable failure = org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () -> {
            try (ApplicationContext started = ApplicationContext.builder().properties(properties).start()) {
                started.getBean(JMSConnectionPool.class);
            }
        });
        StringBuilder messages = new StringBuilder();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            messages.append(cause.getMessage()).append('\n');
        }
        assertTrue(messages.toString().contains("JMSConfigurationProperties.getMaxPoolSize - must be greater than or equal to 1"), messages.toString());
    }

    private void devContext(boolean track) {
        devContext(track, Map.of());
    }

    private void devContext(boolean track, Map<String, String> extra) {
        Map<String, Object> properties = properties(extra);
        properties.put("micronaut.dev.enabled", "true");
        context = ApplicationContext.builder()
            .properties(properties)
            .beanDependencyTrackingEnabled(track)
            .start();
    }

    private static Map<String, Object> properties(Map<String, String> extra) {
        Map<String, Object> properties = new HashMap<>(Artemis.properties());
        properties.put("spec.name", SPEC);
        properties.putAll(extra);
        return properties;
    }

    private void sendAndAwait(ReloadListener listener, String value) throws InterruptedException {
        context.getBean(ReloadProducer.class).send(value);
        awaitTrue(listener + " receives " + value, () -> listener.received.contains(value));
    }

    private void sendTo(String queue, String value) throws jakarta.jms.JMSException {
        try (Connection connection = context.getBean(JMSConnectionPool.class).createConnection();
             Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE)) {
            session.createProducer(session.createQueue(queue)).send(session.createTextMessage(value));
        }
    }

    private static String text(Message message) {
        try {
            return ((TextMessage) message).getText();
        } catch (jakarta.jms.JMSException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The compiled definition of the listener of a spec that is never enabled, as a launcher would register it.
     */
    @SuppressWarnings("unchecked")
    private static BeanDefinition<LateListener> lateListenerDefinition() throws ReflectiveOperationException {
        Class<?> definition = Class.forName(JMSReloaderTest.class.getPackageName() + ".$JMSReloaderTest$LateListener$Definition");
        Constructor<?> constructor = definition.getDeclaredConstructor();
        constructor.setAccessible(true);
        return (BeanDefinition<LateListener>) constructor.newInstance();
    }

    private ClassChangeEvent classChange(Set<ClassLoader> retired, List<ClassChange> changes, ReloadStrategy strategy) {
        return new ClassChangeEvent(this, retired, JMSReloaderTest.class.getClassLoader(), changes, strategy);
    }

    private static Class<?> reloader() throws ClassNotFoundException {
        return Class.forName(RELOADER);
    }

    static void awaitTrue(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting until " + what);
            }
            Thread.sleep(50);
        }
    }

    @JMSListener(CONNECTION_FACTORY_BEAN_NAME)
    @Requires(property = "spec.name", value = SPEC)
    static class ReloadListener {
        final List<String> received = new CopyOnWriteArrayList<>();

        @Queue(QUEUE)
        void receive(@MessageBody String value) {
            received.add(value);
        }
    }

    @JMSProducer(CONNECTION_FACTORY_BEAN_NAME)
    @Requires(property = "spec.name", value = SPEC)
    interface ReloadProducer {
        @Queue(QUEUE)
        void send(@MessageBody String value);

        @Queue(MANUAL_QUEUE)
        void sendManual(@MessageBody String value);

        @Queue(DESERIALIZED_QUEUE)
        void sendDeserialized(@MessageBody String value);
    }

    @JMSListener(CONNECTION_FACTORY_BEAN_NAME)
    @Requires(property = "spec.name", value = SPEC)
    @Requires(property = EXTRA, value = "true")
    static class DeserializingListener {
        final List<String> received = new CopyOnWriteArrayList<>();

        @Queue(value = DESERIALIZED_QUEUE, deserializer = "prefixing")
        void receive(@MessageBody String value) {
            received.add(value);
        }
    }

    @JMSListener(CONNECTION_FACTORY_BEAN_NAME)
    @Requires(property = "spec.name", value = LATE_SPEC)
    static class LateListener {
        final List<String> received = new CopyOnWriteArrayList<>();

        @Queue(LATE_QUEUE)
        void receive(@MessageBody String value) {
            received.add(value);
        }
    }

    /**
     * Produces a deserializer that prefixes what it decodes with the prefix it was created with, as a factory method
     * whose code changes produces a different deserializer.
     */
    @Factory
    @Requires(property = "spec.name", value = SPEC)
    @Requires(property = EXTRA, value = "true")
    static class DeserializerFactory {
        static volatile String prefix = "first";

        @Singleton
        @Named("prefixing")
        Deserializer prefixingDeserializer() {
            String created = prefix;
            return new Deserializer() {
                @Override
                public <T> T deserialize(Message message, Class<T> clazz) {
                    return clazz.cast(created + " " + text(message));
                }
            };
        }
    }

    static final class RecordingObserver implements JMSMessageObserver {
        final List<String> consumed = new CopyOnWriteArrayList<>();

        @Override
        public JMSObservation process(JMSDestinationType destinationType, String destination, Message message) {
            consumed.add(destination);
            return null;
        }
    }

    @Singleton
    @Named("upper")
    @Requires(property = "spec.name", value = SPEC)
    static class UpperCaseSerializer implements Serializer {
        @Override
        public Message serialize(Session session, Object body) {
            try {
                return session.createTextMessage(String.valueOf(body).toUpperCase());
            } catch (jakarta.jms.JMSException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @Factory
    @Requires(property = "spec.name", value = SPEC)
    static class SerializerFactory {
        @Singleton
        @Named("factory")
        Serializer factorySerializer() {
            return new UpperCaseSerializer();
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class BothHandlers implements GlobalJMSListenerErrorHandler, GlobalJMSListenerSuccessHandler {
        @Override
        public void handle(Session session, Message message, Throwable ex) {
        }

        @Override
        public void handle(Session session, Message message) {
        }
    }

    @Singleton
    @Requires(property = "spec.name", value = SPEC)
    static class RegistryCreations implements BeanCreatedEventListener<JMSListenerRegistry> {
        static final AtomicInteger COUNT = new AtomicInteger();

        @Override
        public JMSListenerRegistry onCreated(BeanCreatedEvent<JMSListenerRegistry> event) {
            COUNT.incrementAndGet();
            return event.getBean();
        }
    }
}

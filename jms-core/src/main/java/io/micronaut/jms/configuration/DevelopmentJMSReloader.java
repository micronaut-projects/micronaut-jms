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
package io.micronaut.jms.configuration;

import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.Qualifier;
import io.micronaut.context.WatchableBeanContext;
import io.micronaut.context.annotation.Context;
import io.micronaut.context.annotation.Executable;
import io.micronaut.context.env.DevelopmentActive;
import io.micronaut.context.reload.ClassChange;
import io.micronaut.context.reload.ClassChangeEvent;
import io.micronaut.context.reload.ReloadStrategy;
import io.micronaut.context.watch.BeanDefinitionChange;
import io.micronaut.context.watch.BeanDefinitionWatcher;
import io.micronaut.context.watch.ClassChangeWatcher;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.order.Ordered;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanType;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.jms.annotations.JMSListener;
import io.micronaut.jms.bind.JMSArgumentBinderRegistry;
import io.micronaut.jms.listener.JMSListenerErrorHandler;
import io.micronaut.jms.listener.JMSListenerRegistry;
import io.micronaut.jms.listener.JMSListenerSuccessHandler;
import io.micronaut.jms.observation.JMSMessageObserver;
import io.micronaut.jms.serdes.DefaultSerializerDeserializer;
import io.micronaut.jms.serdes.Deserializer;
import io.micronaut.jms.serdes.Serializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Keeps the JMS listeners and their deserializers in step with the code in development mode. It exists only in
 * development mode, so nothing of it is on the path of a message consumed or produced.
 *
 * <ul>
 *     <li>A definition of a {@link JMSListener} bean registered or removed, or a listener class changed in place,
 *     restarts the listeners: the {@link JMSListenerRegistry}, which stops every listener it started as it is
 *     destroyed, is recreated, then the changed listener beans, then the queue and topic listener processors.</li>
 *     <li>A {@link Serializer}, {@link Deserializer}, {@link JMSListenerErrorHandler},
 *     {@link JMSListenerSuccessHandler} or {@link JMSMessageObserver} definition registered or removed, a class of one
 *     of them, of the binder registry, or of a factory that produces one, changed in place, or a class change applied
 *     in place that retires a classloader, also recreates the default serializer, which caches the JSON mapper, and
 *     the {@link JMSArgumentBinderRegistry}, which caches the deserializer. A bean of the context built from a changed
 *     class, such as a deserializer that a changed factory method produced, is recreated too. The registry of
 *     listeners receives the global handlers and the observers, so recreating it picks up one registered or
 *     removed.</li>
 *     <li>A class change applied in place that touches none of these recreates nothing.</li>
 * </ul>
 *
 * <p>The context creates a recreated processor again at once and gives it the {@link io.micronaut.jms.annotations.Queue}
 * or {@link io.micronaut.jms.annotations.Topic} methods it gave it at startup, so that it registers the listeners again
 * on top of the new beans, in the new registry of listeners. The registry is recreated first, so that the listeners
 * of the previous beans stop before the new ones start. A listener definition registered after startup is not among
 * the methods the context gives a recreated processor, nor does a processor that no listener needed at startup exist
 * to receive it, so the reloader gives the processor of its destination type the methods of such a definition, unless
 * the processor received them already. A {@link io.micronaut.jms.annotations.JMSProducer} client caches nothing but
 * the observers: it resolves its serializer and connection pool on each call, so it is left as it is.</p>
 *
 * <p>The listeners that other code registered through the public methods of the registry, rather than a processor,
 * are handed over to the new registry, still running, so that they keep consuming. They keep the global handlers and
 * observers they were registered with.</p>
 *
 * <p>A change that restarts the application is ignored: the new context starts new listeners, and the one it
 * replaces stops its own as it stops. The registry has no way to stop the listeners of one bean, so a change of one
 * listener restarts all of them. Each bean is recreated through {@link WatchableBeanContext#recreate(Object)}; a
 * context that does not track bean dependencies recreates nothing, and the listeners keep running as they are until a
 * restart.</p>
 *
 * <p>The changed beans are looked for among the singletons the context holds, never among all its definitions:
 * evaluating the conditions of the definitions of unrelated beans could cache a failure that a later registration
 * would have lifted.</p>
 *
 * <p>The watches run after those of other modules. The reloader holds the context only, never a JMS bean: a bean
 * that received one is a dependent of it, which recreating it would destroy along with its watches.</p>
 *
 * @author graemerocher
 * @since 5.3.0
 */
@Internal
@Context
@DevelopmentActive
final class DevelopmentJMSReloader {

    private static final Logger LOG = LoggerFactory.getLogger(DevelopmentJMSReloader.class);

    /**
     * The beans that cache what they were built from: the default serializer, which caches the JSON mapper, and the
     * binder registry, which holds the deserializer it was created with.
     */
    private static final List<Class<?>> REGISTRIES = List.of(DefaultSerializerDeserializer.class, JMSArgumentBinderRegistry.class);

    /**
     * The types of a class whose change makes the registries stale.
     */
    private static final List<Class<?>> REGISTERED_TYPES = List.of(Serializer.class, Deserializer.class, JMSArgumentBinderRegistry.class,
        JMSListenerErrorHandler.class, JMSListenerSuccessHandler.class, JMSMessageObserver.class);

    /**
     * The stereotypes of a listener, on the class or a method.
     */
    private static final List<Class<? extends Annotation>> LISTENER_STEREOTYPES = List.of(JMSListener.class);

    /**
     * The processors of the listener methods, by the annotation of the methods they register listeners for.
     */
    private static final Map<Class<? extends Annotation>, Class<? extends AbstractJMSListenerMethodProcessor<?>>> PROCESSORS = Map.of(
        io.micronaut.jms.annotations.Queue.class, JMSQueueListenerMethodProcessor.class,
        io.micronaut.jms.annotations.Topic.class, JMSTopicListenerMethodProcessor.class);

    /**
     * The listener beans: a {@link JMSListener} on the class, or on an executable method.
     */
    private static final Qualifier<Object> LISTENERS = new ListenerQualifier();

    /**
     * The beans the registries are built from: the serializers, the deserializers, the binder registry, the
     * listener handlers and the observers.
     */
    private static final Qualifier<Object> REGISTERED = new RegisteredQualifier();

    private final BeanContext beanContext;

    /**
     * The listener definitions registered after startup and not removed since, whose methods the reloader gives the
     * processors that did not receive them.
     */
    private final Set<BeanDefinition<?>> addedListeners = Collections.synchronizedSet(new LinkedHashSet<>());

    /**
     * @param beanContext The context, watched when it can be
     */
    DevelopmentJMSReloader(BeanContext beanContext) {
        this.beanContext = beanContext;
        if (beanContext instanceof WatchableBeanContext watchable) {
            watchable.definitions().qualifier(LISTENERS).watch(new ListenerDefinitionsWatcher());
            // one watch, so that a bean that is several of these, such as a serializer that is a deserializer too, restarts once
            watchable.definitions().qualifier(REGISTERED).watch(new RegistryDefinitionsWatcher());
            watchable.classChanges().watch(new ClassWatcher());
        }
    }

    private void onClassChange(ClassChangeEvent change) {
        if (change.strategy() == ReloadStrategy.RESTART) {
            // the new context starts its own listeners, and the one it replaces stops these as it stops
            return;
        }
        if (!change.retiredLoaders().isEmpty()) {
            restartListeners(new Restart(true, List.of(), List.of(), "a reload retired a classloader"));
            return;
        }
        List<String> listeners = new ArrayList<>();
        List<Object> products = new ArrayList<>();
        boolean classesTouchRegistries = collectChangedClasses(change, listeners);
        boolean definitionsTouchRegistries = collectChangedBeans(change, listeners, products);
        boolean registries = classesTouchRegistries || definitionsTouchRegistries;
        if (registries || !listeners.isEmpty()) {
            restartListeners(new Restart(registries, products, listeners,
                registries ? "a serializer, a deserializer, a listener handler or an observer changed" : listeners + " changed"));
        }
    }

    /**
     * Adds the changed classes that are listeners, as the new classloader defines them.
     *
     * @param change The change
     * @param listeners The listener classes, added to
     * @return Whether a changed class is one the registries are built from
     */
    private static boolean collectChangedClasses(ClassChangeEvent change, List<String> listeners) {
        boolean registries = false;
        for (ClassChange classChange : change.changes()) {
            String className = classChange.className();
            Class<?> type = load(className, change.newLoader());
            if (isListener(type)) {
                listeners.add(className);
            }
            if (isRegistered(type)) {
                registries = true;
            }
        }
        return registries;
    }

    /**
     * Adds the listeners, and the beans the registries are built from, among the singletons the context holds that a
     * change applied in place touches: their bean type or a superclass of it, the factory that declares them, or the
     * class their advice intercepts, as the event tells. Only the singletons the context holds are read, so that no
     * condition of a definition is evaluated: a change applied in place leaves the definitions as they were.
     *
     * @param change The change
     * @param listeners The listener classes, added to
     * @param products The beans the registries are built from that the change touches, added to
     * @return Whether a bean the change touches is one the registries are built from
     */
    private boolean collectChangedBeans(ClassChangeEvent change, List<String> listeners, List<Object> products) {
        for (BeanRegistration<?> registration : beanContext.getActiveBeanRegistrations(LISTENERS)) {
            BeanDefinition<?> definition = registration.getBeanDefinition();
            String beanType = definition.getBeanType().getName();
            if (change.affectsDefinition(definition) && declares(definition, LISTENER_STEREOTYPES) && !listeners.contains(beanType)) {
                listeners.add(beanType);
            }
        }
        boolean registries = false;
        for (BeanRegistration<?> registration : beanContext.getActiveBeanRegistrations(REGISTERED)) {
            if (change.affectsDefinition(registration.getBeanDefinition())) {
                // created again, so that one a changed factory method produced is produced again by the new code
                add(products, registration.bean());
                registries = true;
            }
        }
        return registries;
    }

    private static Class<?> load(String className, ClassLoader loader) {
        try {
            return Class.forName(className, false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            // removed, or not loadable on its own: nothing of the new generation is built from it
            return null;
        }
    }

    private static boolean isListener(Class<?> type) {
        // a JMS listener method is registered only on a class that carries the stereotype
        return type != null && hasAnnotation(type.getAnnotations(), JMSListener.class);
    }

    private static boolean isRegistered(Class<?> type) {
        if (type == null) {
            return false;
        }
        for (Class<?> registeredType : REGISTERED_TYPES) {
            if (registeredType.isAssignableFrom(type)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether an annotation is present, or is the stereotype of one that is.
     */
    private static boolean hasAnnotation(Annotation[] annotations, Class<? extends Annotation> wanted) {
        for (Annotation annotation : annotations) {
            Class<? extends Annotation> annotationType = annotation.annotationType();
            if (annotationType == wanted || annotationType.isAnnotationPresent(wanted)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a definition carries one of the stereotypes, on the class or an executable method.
     *
     * @param definition The definition
     * @param stereotypes The stereotypes
     * @return Whether one is there
     */
    private static boolean declares(BeanDefinition<?> definition, List<Class<? extends Annotation>> stereotypes) {
        try {
            for (Class<? extends Annotation> stereotype : stereotypes) {
                if (definition.getAnnotationMetadata().hasStereotype(stereotype)) {
                    return true;
                }
            }
            for (ExecutableMethod<?, ?> method : definition.getExecutableMethods()) {
                for (Class<? extends Annotation> stereotype : stereotypes) {
                    if (method.getAnnotationMetadata().hasStereotype(stereotype)) {
                        return true;
                    }
                }
            }
            return false;
        } catch (RuntimeException | LinkageError e) {
            // a method that no longer resolves: what it was is unknown, so it counts
            return true;
        }
    }

    /**
     * Whether a bean is one the registries are built from: a serializer, a deserializer, the binder registry, a
     * listener handler or an observer.
     */
    private static boolean isRegisteredBean(BeanType<?> candidate) {
        Class<?> beanType = candidate.getBeanType();
        for (Class<?> registeredType : REGISTERED_TYPES) {
            if (registeredType.isAssignableFrom(beanType)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Recreates the registry of listeners, which stops every listener it started, what changed, and the processors.
     * The context creates a processor again at once and gives it the listener methods, as at startup, so that it
     * registers the listeners again on top of the new beans, in the new registry. The listeners that other code
     * registered are handed over to the new registry, and the processors are given the methods of the listener
     * definitions registered after startup.
     *
     * @param restart What to recreate, and why
     */
    private void restartListeners(Restart restart) {
        if (!(beanContext instanceof WatchableBeanContext context)) {
            return;
        }
        List<AbstractJMSListenerMethodProcessor<?>> processors = new ArrayList<>();
        for (BeanRegistration<AbstractJMSListenerMethodProcessor> registration : beanContext.getActiveBeanRegistrations(AbstractJMSListenerMethodProcessor.class)) {
            processors.add(registration.bean());
        }
        // a registry without a processor holds the consumers that other code registered, and still gives new ones its
        // handlers and observers
        boolean running = !processors.isEmpty() || !beanContext.getActiveBeanRegistrations(JMSListenerRegistry.class).isEmpty();
        if (running && context.isRecreateSupported()) {
            LOG.debug("Restarting the JMS listeners: {}", restart.reason());
            recreate(context, processors, restart);
        }
        // also when no processor was needed so far, such as for the first listener of a destination type
        giveAddedListeners();
    }

    /**
     * Recreates the registries of listeners, keeping the listeners that other code registered, what changed, and the
     * processors.
     *
     * @param context The context
     * @param processors The processors the context holds
     * @param restart What to recreate
     */
    private void recreate(WatchableBeanContext context, List<AbstractJMSListenerMethodProcessor<?>> processors, Restart restart) {
        // taken first: recreating one destroys the beans that received it, as the graph records them. The registry of
        // listeners goes first, so that the listeners of the previous beans stop before any is registered again; the
        // processors go last, recreated already, and so skipped, when a bean they received was
        Set<io.micronaut.jms.listener.JMSListener> annotated = Collections.newSetFromMap(new IdentityHashMap<>());
        for (AbstractJMSListenerMethodProcessor<?> processor : processors) {
            annotated.addAll(processor.registeredListeners());
        }
        List<Object> beans = new ArrayList<>();
        Map<BeanRegistration<JMSListenerRegistry>, JMSListenerRegistry.HandedOver> handedOver = new LinkedHashMap<>();
        for (BeanRegistration<JMSListenerRegistry> registration : beanContext.getActiveBeanRegistrations(JMSListenerRegistry.class)) {
            // the listeners of the processors stop with the registry, the others keep running in the new one
            handedOver.put(registration, registration.bean().handOver(listener -> !annotated.contains(listener)));
            add(beans, registration.bean());
        }
        for (Object product : restart.products()) {
            add(beans, product);
        }
        if (!restart.listeners().isEmpty()) {
            addListenerBeans(beans, restart.listeners());
        }
        if (restart.registries()) {
            addRegistryBeans(beans);
        }
        for (AbstractJMSListenerMethodProcessor<?> processor : processors) {
            add(beans, processor);
        }
        try {
            for (Object bean : beans) {
                // false for a bean destroyed with one recreated before it
                context.recreate(bean);
            }
        } finally {
            adopt(handedOver);
        }
    }

    /**
     * Gives the listeners handed over to the registry that replaced the one that held them, or back to that one when
     * it was not replaced. A registry that was destroyed and not replaced stops them.
     *
     * @param handedOver The listeners each registry handed over
     */
    private void adopt(Map<BeanRegistration<JMSListenerRegistry>, JMSListenerRegistry.HandedOver> handedOver) {
        for (Map.Entry<BeanRegistration<JMSListenerRegistry>, JMSListenerRegistry.HandedOver> entry : handedOver.entrySet()) {
            JMSListenerRegistry.HandedOver listeners = entry.getValue();
            if (listeners.isEmpty()) {
                continue;
            }
            BeanRegistration<JMSListenerRegistry> previous = entry.getKey();
            try {
                currentRegistry(previous.getBeanDefinition()).adopt(listeners);
            } catch (RuntimeException e) {
                LOG.error("Unable to hand the JMS listeners registered through {} over to its new instance, so they stop", previous.bean(), e);
                previous.bean().adopt(listeners);
            }
        }
    }

    private JMSListenerRegistry currentRegistry(BeanDefinition<JMSListenerRegistry> definition) {
        for (BeanRegistration<JMSListenerRegistry> registration : beanContext.getActiveBeanRegistrations(JMSListenerRegistry.class)) {
            if (registration.getBeanDefinition().equals(definition)) {
                return registration.bean();
            }
        }
        return beanContext.getBean(definition);
    }

    /**
     * Gives the processor of each destination type the methods of the listener definitions registered after startup
     * that it did not receive: the context gives a recreated processor only the methods it gave it at startup, and a
     * processor that no listener needed until now is created for them.
     */
    private void giveAddedListeners() {
        List<BeanDefinition<?>> added;
        synchronized (addedListeners) {
            added = new ArrayList<>(addedListeners);
        }
        if (added.isEmpty()) {
            return;
        }
        for (Map.Entry<Class<? extends Annotation>, Class<? extends AbstractJMSListenerMethodProcessor<?>>> entry : PROCESSORS.entrySet()) {
            Map<BeanDefinition<Object>, List<ExecutableMethod<Object, ?>>> methods = methodsAnnotated(added, entry.getKey());
            if (methods.isEmpty()) {
                continue;
            }
            AbstractJMSListenerMethodProcessor<?> processor = beanContext.findBean(entry.getValue()).orElse(null);
            if (processor == null) {
                continue;
            }
            for (Map.Entry<BeanDefinition<Object>, List<ExecutableMethod<Object, ?>>> listener : methods.entrySet()) {
                BeanDefinition<Object> definition = listener.getKey();
                // a definition whose bean the context cannot resolve, such as one whose conditions fail, stays inactive
                if (processor.wasGiven(definition) || !beanContext.containsBean(definition.getBeanType())) {
                    continue;
                }
                try {
                    for (ExecutableMethod<Object, ?> method : listener.getValue()) {
                        processor.process(definition, method);
                    }
                } catch (RuntimeException e) {
                    LOG.error("Unable to register the JMS listeners of {} after it was registered", definition.getBeanType().getName(), e);
                }
            }
        }
    }

    /**
     * The methods marked for processing at startup that carry the annotation, of each definition, as the context gives
     * them to a processor.
     */
    @SuppressWarnings("unchecked")
    private static Map<BeanDefinition<Object>, List<ExecutableMethod<Object, ?>>> methodsAnnotated(List<BeanDefinition<?>> definitions,
                                                                                                   Class<? extends Annotation> annotationType) {
        Map<BeanDefinition<Object>, List<ExecutableMethod<Object, ?>>> annotated = new LinkedHashMap<>();
        for (BeanDefinition<?> candidate : definitions) {
            BeanDefinition<Object> definition = (BeanDefinition<Object>) candidate;
            for (ExecutableMethod<Object, ?> method : definition.getExecutableMethodsForProcessing()) {
                if (method.getAnnotationMetadata().getAnnotationTypesByStereotype(Executable.class).contains(annotationType)) {
                    annotated.computeIfAbsent(definition, ignored -> new ArrayList<>()).add(method);
                }
            }
        }
        return annotated;
    }

    /**
     * Takes the listener beans of the changed listener classes.
     *
     * @param beans The beans to recreate, added to
     * @param listeners The listener classes that changed
     */
    private void addListenerBeans(List<Object> beans, List<String> listeners) {
        Set<String> names = new HashSet<>(listeners);
        for (BeanRegistration<?> registration : beanContext.getActiveBeanRegistrations(LISTENERS)) {
            if (names.contains(registration.getBeanDefinition().getBeanType().getName())) {
                add(beans, registration.bean());
            }
        }
    }

    /**
     * Takes the default serializer and the binder registry.
     *
     * @param beans The beans to recreate, added to
     */
    private void addRegistryBeans(List<Object> beans) {
        for (Class<?> type : REGISTRIES) {
            for (BeanRegistration<?> registration : beanContext.getActiveBeanRegistrations(type)) {
                add(beans, registration.bean());
            }
        }
    }

    private static void add(List<Object> beans, Object bean) {
        for (Object taken : beans) {
            if (taken == bean) {
                return;
            }
        }
        beans.add(bean);
    }

    private static List<String> names(BeanDefinitionChange<?> change) {
        List<String> changed = new ArrayList<>();
        for (BeanDefinition<?> definition : change.removed()) {
            changed.add(definition.getBeanType().getName());
        }
        for (BeanDefinition<?> definition : change.added()) {
            changed.add(definition.getBeanType().getName());
        }
        return changed;
    }

    private static boolean ignored(BeanDefinitionChange<?> change) {
        return change.initial() || (change.added().isEmpty() && change.removed().isEmpty());
    }

    /**
     * What a restart recreates.
     *
     * @param registries Whether to recreate the default serializer and the binder registry, and the beans that
     * received them
     * @param products The beans the registries are built from that changed, recreated
     * @param listeners The listener classes that changed, whose beans are recreated
     * @param reason Why, for the log
     */
    private record Restart(boolean registries, List<Object> products, List<String> listeners, String reason) {
    }

    /**
     * Restarts the listeners when a listener definition is registered or removed. The first batch is what the
     * processors were given at startup.
     */
    private final class ListenerDefinitionsWatcher implements BeanDefinitionWatcher<Object>, Ordered {
        @Override
        public void onChange(BeanDefinitionChange<Object> change) {
            if (!ignored(change)) {
                synchronized (addedListeners) {
                    change.removed().forEach(addedListeners::remove);
                    addedListeners.addAll(change.added());
                }
                restartListeners(new Restart(false, List.of(), names(change), "listener definitions changed"));
            }
        }

        @Override
        public int getOrder() {
            return Ordered.LOWEST_PRECEDENCE;
        }
    }

    /**
     * Selects the listener beans, whether the listener stereotype is on the class or on a method. The class metadata
     * of a bean is read first, which needs nothing loaded. The methods are read only for a bean that requires method
     * processing; that skips the executable methods of every other bean, and the class that holds them. A reference,
     * which has no methods to read, is kept when it requires method processing.
     */
    private static final class ListenerQualifier implements Qualifier<Object> {
        @Override
        public <B extends BeanType<Object>> Stream<B> reduce(Class<Object> beanType, Stream<B> candidates) {
            return candidates.filter(ListenerQualifier::isListenerBean);
        }

        @Override
        public boolean doesQualify(Class<Object> beanType, BeanType<Object> candidate) {
            return isListenerBean(candidate);
        }

        private static boolean isListenerBean(BeanType<?> candidate) {
            if (hasStereotype(candidate.getAnnotationMetadata())) {
                return true;
            }
            if (!candidate.requiresMethodProcessing()) {
                return false;
            }
            if (!(candidate instanceof BeanDefinition<?> definition)) {
                return true;
            }
            for (ExecutableMethod<?, ?> method : definition.getExecutableMethods()) {
                if (hasStereotype(method.getAnnotationMetadata())) {
                    return true;
                }
            }
            return false;
        }

        private static boolean hasStereotype(AnnotationMetadata metadata) {
            for (Class<? extends Annotation> stereotype : LISTENER_STEREOTYPES) {
                if (metadata.hasStereotype(stereotype)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public String toString() {
            return "listeners";
        }
    }

    /**
     * Selects the beans the registries are built from: a serializer, a deserializer, the binder registry, a listener
     * handler or an observer.
     */
    private static final class RegisteredQualifier implements Qualifier<Object> {
        @Override
        public <B extends BeanType<Object>> Stream<B> reduce(Class<Object> beanType, Stream<B> candidates) {
            return candidates.filter(DevelopmentJMSReloader::isRegisteredBean);
        }

        @Override
        public boolean doesQualify(Class<Object> beanType, BeanType<Object> candidate) {
            return isRegisteredBean(candidate);
        }

        @Override
        public String toString() {
            return "serializers, deserializers, listener handlers and observers";
        }
    }

    /**
     * Recreates the registries when a serializer, deserializer, binder registry, listener handler or observer
     * definition is registered or removed. The first batch is what they were built from.
     */
    private final class RegistryDefinitionsWatcher implements BeanDefinitionWatcher<Object>, Ordered {
        @Override
        public void onChange(BeanDefinitionChange<Object> change) {
            if (!ignored(change)) {
                restartListeners(new Restart(true, List.of(), List.of(), names(change) + " registered or removed"));
            }
        }

        @Override
        public int getOrder() {
            return Ordered.LOWEST_PRECEDENCE;
        }
    }

    /**
     * Follows a class change applied in place.
     */
    private final class ClassWatcher implements ClassChangeWatcher, Ordered {
        @Override
        public void onChange(ClassChangeEvent change) {
            onClassChange(change);
        }

        @Override
        public int getOrder() {
            return Ordered.LOWEST_PRECEDENCE;
        }
    }

}

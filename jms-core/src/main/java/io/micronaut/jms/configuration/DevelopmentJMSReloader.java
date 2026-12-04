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
import io.micronaut.jms.serdes.DefaultSerializerDeserializer;
import io.micronaut.jms.serdes.Deserializer;
import io.micronaut.jms.serdes.Serializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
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
 *     <li>A {@link Serializer}, {@link Deserializer}, {@link JMSListenerErrorHandler} or
 *     {@link JMSListenerSuccessHandler} definition registered or removed, a class of one of them, of the binder
 *     registry, or of a factory that produces one, changed in place, or a class change applied in place that retires
 *     a classloader, also recreates the default serializer, which caches the JSON mapper, and the
 *     {@link JMSArgumentBinderRegistry}, which caches the deserializer. The registry of listeners receives the global
 *     handlers, so recreating it picks up a handler registered or removed.</li>
 *     <li>A class change applied in place that touches none of these recreates nothing.</li>
 * </ul>
 *
 * <p>The context creates a recreated processor again at once and gives it the {@link io.micronaut.jms.annotations.Queue}
 * or {@link io.micronaut.jms.annotations.Topic} methods it gave it at startup, so that it registers the listeners again
 * on top of the new beans, in the new registry of listeners. The registry is recreated first, so that the listeners
 * of the previous beans stop before the new ones start. A {@link io.micronaut.jms.annotations.JMSProducer} client caches nothing: it resolves its
 * serializer and connection pool on each call, so it is left as it is.</p>
 *
 * <p>A change that restarts the application is ignored: the new context starts new listeners, and the one it
 * replaces stops its own as it stops. The registry has no way to stop the listeners of one bean, so a change of one
 * listener restarts all of them. Each bean is recreated through {@link WatchableBeanContext#recreate(Object)}; a
 * context that does not track bean dependencies recreates nothing, and the listeners keep running as they are until a
 * restart.</p>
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
        JMSListenerErrorHandler.class, JMSListenerSuccessHandler.class);

    /**
     * The stereotypes of a listener, on the class or a method.
     */
    private static final List<Class<? extends Annotation>> LISTENER_STEREOTYPES = List.of(JMSListener.class);

    /**
     * The listener beans: a {@link JMSListener} on the class, or on an executable method.
     */
    private static final Qualifier<Object> LISTENERS = new ListenerQualifier();

    /**
     * The beans the registries are built from: the serializers, the deserializers, the binder registry and the
     * listener handlers.
     */
    private static final Qualifier<Object> REGISTERED = new RegisteredQualifier();

    private final BeanContext beanContext;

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
            restartListeners(true, List.of(), "a reload retired a classloader");
            return;
        }
        List<String> listeners = new ArrayList<>();
        boolean classesTouchRegistries = collectChangedClasses(change, listeners);
        boolean definitionsTouchRegistries = collectChangedDefinitions(change, listeners);
        boolean registries = classesTouchRegistries || definitionsTouchRegistries;
        if (registries || !listeners.isEmpty()) {
            restartListeners(registries, listeners, registries ? "a serializer, a deserializer or a listener handler changed" : listeners + " changed");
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
     * Adds the listeners among the definitions the change touches, as the beans were when the context was compiled: a
     * change applied in place leaves the definitions as they were.
     *
     * @param change The change
     * @param listeners The listener classes, added to
     * @return Whether a definition the change touches is one the registries are built from
     */
    private boolean collectChangedDefinitions(ClassChangeEvent change, List<String> listeners) {
        boolean registries = false;
        for (BeanDefinition<?> definition : changedDefinitions(change)) {
            String beanType = definition.getBeanType().getName();
            if (declares(definition, LISTENER_STEREOTYPES) && !listeners.contains(beanType)) {
                listeners.add(beanType);
            }
            if (isRegisteredBean(definition)) {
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
     * The definitions of the context built from a class of a change applied in place: its bean type or a superclass
     * of it, the factory that declares it, or the class its advice intercepts, as the event tells.
     *
     * @param change The change
     * @return The definitions
     */
    private List<BeanDefinition<?>> changedDefinitions(ClassChangeEvent change) {
        List<BeanDefinition<?>> changed = new ArrayList<>();
        for (BeanDefinition<?> definition : beanContext.getAllBeanDefinitions()) {
            if (change.affectsDefinition(definition)) {
                changed.add(definition);
            }
        }
        return changed;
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
     * Whether a bean is one the registries are built from: a serializer, a deserializer, the binder registry or a
     * listener handler.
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
     * Recreates the registry of listeners, which stops every listener, what changed, and the processors. The context
     * creates a processor again at once and gives it the listener methods, as at startup, so that it registers the
     * listeners again on top of the new beans, in the new registry.
     *
     * @param registries Whether to recreate the default serializer and the binder registry, and the beans that
     * received them
     * @param listeners The listener classes that changed, whose beans are recreated
     * @param reason Why, for the log
     */
    private void restartListeners(boolean registries, List<String> listeners, String reason) {
        if (!(beanContext instanceof WatchableBeanContext context)) {
            return;
        }
        // taken first: recreating one destroys the beans that received it, as the graph records them. The registry of
        // listeners goes first, so that the listeners of the previous beans stop before any is registered again; the
        // processors go last, recreated already, and so skipped, when a registry they received was
        List<Object> beans = new ArrayList<>();
        for (BeanRegistration<JMSListenerRegistry> registration : beanContext.getActiveBeanRegistrations(JMSListenerRegistry.class)) {
            add(beans, registration.bean());
        }
        if (!listeners.isEmpty()) {
            addListenerBeans(beans, listeners);
        }
        if (registries) {
            addRegistryBeans(beans);
        }
        boolean processors = false;
        for (BeanRegistration<AbstractJMSListenerMethodProcessor> registration : beanContext.getActiveBeanRegistrations(AbstractJMSListenerMethodProcessor.class)) {
            add(beans, registration.bean());
            processors = true;
        }
        if (!processors) {
            return;
        }
        LOG.debug("Restarting the JMS listeners: {}", reason);
        for (Object bean : beans) {
            // false for a bean destroyed with one recreated before it, and for all of them in a context that does
            // not track bean dependencies: they are kept, and the listeners keep running until a restart
            context.recreate(bean);
        }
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
     * Restarts the listeners when a listener definition is registered or removed. The first batch is what the
     * processors were given at startup.
     */
    private final class ListenerDefinitionsWatcher implements BeanDefinitionWatcher<Object>, Ordered {
        @Override
        public void onChange(BeanDefinitionChange<Object> change) {
            if (!ignored(change)) {
                restartListeners(false, names(change), "listener definitions changed");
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
     * Selects the beans the registries are built from: a serializer, a deserializer, the binder registry or a
     * listener handler.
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
            return "serializers, deserializers and listener handlers";
        }
    }

    /**
     * Recreates the registries when a serializer, deserializer, binder registry or listener handler definition is
     * registered or removed. The first batch is what they were built from.
     */
    private final class RegistryDefinitionsWatcher implements BeanDefinitionWatcher<Object>, Ordered {
        @Override
        public void onChange(BeanDefinitionChange<Object> change) {
            if (!ignored(change)) {
                restartListeners(true, List.of(), names(change) + " registered or removed");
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

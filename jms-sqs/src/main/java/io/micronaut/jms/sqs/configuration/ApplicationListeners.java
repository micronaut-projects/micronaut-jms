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
package io.micronaut.jms.sqs.configuration;

import io.micronaut.context.BeanContext;
import io.micronaut.context.BeanDependencyGraph;
import io.micronaut.context.ConfigurableBeanContext;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.context.event.BeanInitializedEventListener;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanDefinitionReference;
import io.micronaut.inject.QualifiedBeanType;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The listeners of the application that customize beans as the context creates or initializes them. What such a
 * listener gives a bean, an execution interceptor or a credentials provider given to an SQS client builder for instance, is not
 * injected, so the context does not see it as it decides what a restart retains: a retained client would keep running
 * it after the restart replaced its class, and keep the retired generation reachable. A bean made from a bean such a
 * listener applies to is therefore not retained, whatever the listener did, rather than the objects the SDK built
 * from it being read.
 *
 * <p>Read once, from the definitions of the context, as the context stops for a restart.</p>
 *
 * @author graemerocher
 * @since 5.3.0
 */
@Internal
final class ApplicationListeners {

    private static final Logger LOG = LoggerFactory.getLogger(ApplicationListeners.class);
    private static final List<Class<?>> LISTENER_TYPES = List.of(BeanCreatedEventListener.class, BeanInitializedEventListener.class);

    private final BeanContext beanContext;
    private final List<Listener> listeners;

    /**
     * @param beanContext The context
     * @param isApplicationClass Whether a class is of the application, which the restart replaces
     */
    ApplicationListeners(BeanContext beanContext, Predicate<Class<?>> isApplicationClass) {
        this(beanContext, isApplicationClass, List.of(), List.of());
    }

    /**
     * @param beanContext The context
     * @param isApplicationClass Whether a class is of the application, which the restart replaces
     * @param changed The definitions that the restart adds or changes, read from the new generation: those of listeners
     * apply to the next context, which adopts what is retained
     * @param unreadable The changed classes that could not be read, any of which may be a listener of any bean
     */
    ApplicationListeners(BeanContext beanContext, Predicate<Class<?>> isApplicationClass,
                         Collection<BeanDefinition<?>> changed, Collection<String> unreadable) {
        this.beanContext = beanContext;
        List<Listener> found = new ArrayList<>();
        List<BeanDefinitionReference<?>> references = references(beanContext);
        if (references == null) {
            // any of them may be a listener of any bean
            found.add(new Listener("of the unreadable bean definitions of the context", Object.class));
            references = List.of();
        }
        for (Class<?> listenerType : LISTENER_TYPES) {
            addRunning(found, beanContext, listenerType, isApplicationClass);
            // disabled for now, by a condition on the configuration for instance, which the restart may change: it may
            // customize the beans of the next context
            for (BeanDefinitionReference<?> reference : references) {
                BeanDefinition<?> definition = applicationListener(beanContext, reference, listenerType, isApplicationClass);
                if (definition != null) {
                    found.add(listener(definition, listenerType));
                }
            }
            // of the new generation, so of the application
            for (BeanDefinition<?> definition : changed) {
                if (definition.isCandidateBean(Argument.of(listenerType))) {
                    found.add(listener(definition, listenerType));
                }
            }
        }
        for (String className : unreadable) {
            found.add(new Listener(className, Object.class));
        }
        this.listeners = List.copyOf(found);
    }

    /**
     * Adds the listeners of the application that the context runs.
     */
    private static void addRunning(List<Listener> found, BeanContext beanContext, Class<?> listenerType,
                                   Predicate<Class<?>> isApplicationClass) {
        for (BeanDefinition<?> definition : beanContext.getBeanDefinitions(listenerType)) {
            // a listener a factory of the application produces, a lambda for instance, is typed by the interface: its
            // definition, and the factory that declares it, are of the application
            if (isApplicationClass.test(definition.getBeanType())
                || isApplicationClass.test(definition.getClass())
                || definition.getDeclaringType().filter(isApplicationClass).isPresent()) {
                found.add(listener(definition, listenerType));
            }
        }
    }

    /**
     * Every reference the context was given, as it read them: the context forgets one once a condition of it fails.
     *
     * @return The references, or {@code null} if they cannot be read
     */
    private static @Nullable List<BeanDefinitionReference<?>> references(BeanContext beanContext) {
        try {
            Predicate<QualifiedBeanType<?>> beans = beanContext.getBeansPredicate();
            List<BeanDefinitionReference<?>> references = new ArrayList<>();
            for (BeanDefinitionReference<?> reference : beanContext.getContextConfiguration().getBeanDefinitionsProvider()
                .provide(beanContext.getClassLoader())) {
                if (beans == null || beans.test(reference)) {
                    references.add(reference);
                }
            }
            return references;
        } catch (RuntimeException | LinkageError e) {
            LOG.debug("Unable to read the bean definition references of the context: {}", e.getMessage(), e);
            return null;
        }
    }

    /**
     * The definition of a listener of the application, which the context may not run, as a condition of it fails.
     */
    private static @Nullable BeanDefinition<?> applicationListener(BeanContext beanContext, BeanDefinitionReference<?> reference,
                                                              Class<?> listenerType, Predicate<Class<?>> isApplicationClass) {
        try {
            if (!reference.isPresent()
                || !(isApplicationClass.test(reference.getClass()) || isApplicationClass.test(reference.getBeanType()))
                || !reference.isCandidateBean(Argument.of(listenerType))) {
                return null;
            }
            // an enabled one too, which is counted twice: a definition of the same type may be the enabled one
            return reference.load(beanContext);
        } catch (RuntimeException | LinkageError e) {
            // a reference that cannot be read now cannot be enabled by the restart either: the classes it needs are
            // missing, unless the restart adds them, and a changed class is read as the restart starts
            return null;
        }
    }

    private static Listener listener(BeanDefinition<?> definition, Class<?> listenerType) {
        List<Argument<?>> arguments = definition.getTypeArguments(listenerType);
        return new Listener(definition.getBeanType().getName(), arguments.isEmpty() ? Object.class : arguments.get(0).getType());
    }

    /**
     * The first listener of the application that applies to the bean of a definition, or to a bean it was made from:
     * one it received, or one of those received, as the dependency graph of the context records them, or else the
     * arguments it was created with.
     *
     * @param definition The definition
     * @return What the listener applies to, for the log, or null when none does
     */
    @Nullable String customizing(BeanDefinition<?> definition) {
        if (listeners.isEmpty()) {
            return null;
        }
        for (Class<?> type : madeFrom(definition)) {
            for (Listener listener : listeners) {
                if (listens(listener.listened(), type)) {
                    return "the listener " + listener.type() + " of the application customizes the " + type.getName() + " it is made from";
                }
            }
        }
        return null;
    }

    /**
     * Whether a listener of a type applies to beans of another. A listener that the restart adds is read from the new
     * generation, so a class of the application it listens to is not the class of the same name that the context being
     * stopped made its beans of: the type and its supertypes are compared by name too.
     */
    private static boolean listens(Class<?> listened, Class<?> type) {
        return listened.isAssignableFrom(type) || hierarchyNames(type).contains(listened.getName());
    }

    /**
     * The names of a type, its superclasses and the interfaces they implement.
     */
    private static Set<String> hierarchyNames(Class<?> type) {
        Set<String> names = new HashSet<>();
        // by class rather than name: two classes of one name from two classloaders have different supertypes
        Set<Class<?>> visited = new HashSet<>();
        Deque<Class<?>> pending = new ArrayDeque<>();
        pending.add(type);
        while (!pending.isEmpty()) {
            Class<?> current = pending.poll();
            if (visited.add(current)) {
                names.add(current.getName());
                if (current.getSuperclass() != null) {
                    pending.add(current.getSuperclass());
                }
                pending.addAll(Arrays.asList(current.getInterfaces()));
            }
        }
        return names;
    }

    private Set<Class<?>> madeFrom(BeanDefinition<?> definition) {
        Set<Class<?>> types = new LinkedHashSet<>();
        types.add(definition.getBeanType());
        BeanDependencyGraph graph = beanContext instanceof ConfigurableBeanContext configurable ? configurable.findDependencyGraph().orElse(null) : null;
        if (graph != null) {
            for (BeanDefinition<?> dependency : graph.transitiveDependenciesOf(definition)) {
                types.add(dependency.getBeanType());
            }
        } else {
            for (Argument<?> argument : definition.getConstructor().getArguments()) {
                types.add(argument.getType());
            }
        }
        return types;
    }

    /**
     * A listener of the application, and the type of the beans it listens to.
     *
     * @param type The name of the class of the listener
     * @param listened The type it listens to
     */
    private record Listener(String type, Class<?> listened) {
    }
}

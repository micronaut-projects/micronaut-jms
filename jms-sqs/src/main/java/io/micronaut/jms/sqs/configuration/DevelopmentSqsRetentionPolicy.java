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
import io.micronaut.context.BeanLocator;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.ConfigurableBeanContext;
import io.micronaut.context.annotation.ConfigurationReader;
import io.micronaut.context.annotation.Property;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.annotation.Value;
import io.micronaut.context.env.DevelopmentActive;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.context.reload.BeanRetentionPolicy;
import io.micronaut.context.reload.ClassChange;
import io.micronaut.context.reload.ClassChangeEvent;
import io.micronaut.context.reload.ReloadStrategy;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.value.PropertyResolver;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanDefinitionReference;
import io.micronaut.inject.FieldInjectionPoint;
import io.micronaut.inject.MethodInjectionPoint;
import io.micronaut.jms.configuration.properties.JMSConfigurationProperties;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import jakarta.jms.ConnectionFactory;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.SqsClientBuilder;

import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static io.micronaut.jms.sqs.configuration.properties.SqsConfigurationProperties.PREFIX;

/**
 * Decides, in development mode only, whether the SQS connection factory and pool that {@link SqsConfiguration} and
 * {@link JmsConnectionPoolSQSConnectionFactory} declare {@link io.micronaut.context.annotation.Retain retained} may
 * survive a restart. It refuses:
 *
 * <ul>
 *     <li>an {@link SqsClient}, and so the connection factory and the pool that hold it, whose class, credentials,
 *     endpoint or auth scheme provider, auth schemes, or execution interceptors, metric publishers, retry strategy
 *     or scheduled executor of its override configuration, are classes of the application, which a
 *     {@code BeanCreatedEventListener} of the application may give it: the retained client would keep running them,
 *     and the retired generation reachable, after the restart replaced them;</li>
 *     <li>the connection factory made from an {@link SqsClientBuilder}, which builds a client from it for each
 *     connection: a builder does not tell what providers it was given;</li>
 *     <li>an {@link SqsClientBuilder} or {@link SqsClient} made from a bean that a {@code BeanCreatedEventListener} or
 *     {@code BeanInitializedEventListener} of the application applies to, such as the builder, whatever the listener
 *     gave it: a builder does not tell what providers it was given, and the client tells only some of what it holds.
 *     This is decided from the definitions of the context and its dependency graph, so it holds whether or not
 *     micronaut-aws has development support of its own. A listener that the restart adds or changes counts too: the
 *     context being stopped is told of the changed classes before it decides what it retains, and the definitions
 *     among them are read from the new generation;</li>
 *     <li>the connection factory and the pool, and the client and the builder, when a bean they hold reads a property
 *     through {@code @Value} or {@code @Property} outside {@value JMSConfigurationProperties#PREFIX} and
 *     {@value SqsConfiguration#AWS_PREFIX}, whose change would not release them: an endpoint the client was built
 *     with for instance. A configuration bean they hold is observed by the context, whatever its prefix;</li>
 *     <li>the connection factory and the pool when a bean they hold, such as the credentials and region providers of
 *     micronaut-aws, received the environment or the context, which stop with the context. The context refuses them
 *     too, but warns on every restart; this is how they are made by default, so it is refused here and said at
 *     debug level.</li>
 * </ul>
 *
 * <p>It abstains on every other bean. It exists only in development mode, so nothing of it is on the path of a
 * message.</p>
 *
 * @author graemerocher
 * @since 5.3.0
 */
@Internal
@Singleton
@DevelopmentActive
@Requires(property = PREFIX + ".enabled", value = StringUtils.TRUE)
final class DevelopmentSqsRetentionPolicy implements BeanRetentionPolicy, ApplicationEventListener<ClassChangeEvent> {

    private static final Logger LOG = LoggerFactory.getLogger(DevelopmentSqsRetentionPolicy.class);

    /**
     * The prefixes whose change releases the beans this module retains, so that a property read under them needs no
     * more.
     */
    private static final List<String> RELEASING_PREFIXES = List.of(JMSConfigurationProperties.PREFIX, SqsConfiguration.AWS_PREFIX);

    /**
     * A placeholder of a {@code @Value}: the property it names comes before a default.
     */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^}]+)}");
    private static final Pattern ESCAPED_DEFAULT = Pattern.compile("(.+)?:`([^`]+?)`");

    private final BeanContext beanContext;
    private final Predicate<Class<?>> isApplicationClass;
    private ApplicationListeners listeners;
    /**
     * The definitions that the restart under way adds or changes, read from the new generation.
     */
    private List<BeanDefinition<?>> changedDefinitions = List.of();
    /**
     * The changed classes that could not be read, which may be listeners.
     */
    private List<String> unreadable = List.of();

    /**
     * @param beanContext The context, whose dependency graph tells what a retained bean holds
     */
    @Inject
    DevelopmentSqsRetentionPolicy(BeanContext beanContext) {
        this(beanContext, DevelopmentSqsRetentionPolicy::isApplicationClass);
    }

    /**
     * @param beanContext The context, whose dependency graph tells what a retained bean holds
     * @param isApplicationClass Whether a class is of the application, which the restart replaces
     */
    DevelopmentSqsRetentionPolicy(BeanContext beanContext, Predicate<Class<?>> isApplicationClass) {
        this.beanContext = beanContext;
        this.isApplicationClass = isApplicationClass;
    }

    @Override
    public Decision decide(BeanRegistration<?> registration) {
        Object bean = registration.bean();
        String applicationClass = null;
        if (bean instanceof SqsClient client) {
            applicationClass = applicationClassOf(client);
        }
        if (applicationClass != null) {
            LOG.debug("The SQS client [{}] is not retained across the restart: it holds the class [{}] of the application", bean, applicationClass);
            return Decision.REFUSE;
        }
        if (bean instanceof SqsClient || bean instanceof SqsClientBuilder) {
            // what a listener of the application gave the builder is not injected, and a builder does not tell it
            String customized = listeners().customizing(registration.getBeanDefinition());
            if (customized != null) {
                LOG.debug("The SQS client or builder [{}] is not retained across the restart: {}", bean, customized);
                return Decision.REFUSE;
            }
        }
        if (bean instanceof SqsClient || bean instanceof SqsClientBuilder || isRetainedHere(registration.getBeanDefinition())) {
            String property = propertyNotReleasing(registration);
            if (property != null) {
                LOG.debug("The SQS bean [{}] is not retained across the restart: {}, outside the prefixes whose change releases it", bean, property);
                return Decision.REFUSE;
            }
        }
        if (isMadeFromBuilder(registration.getBeanDefinition())) {
            // it builds a client from the builder for each connection, which no policy sees
            LOG.debug("The SQS connection factory [{}] is not retained across the restart: it builds its clients from a builder, whose providers cannot be read back", bean);
            return Decision.REFUSE;
        }
        if (isRetainedHere(registration.getBeanDefinition())) {
            BeanDefinition<?> bound = contextBoundDependency(registration);
            if (bound != null) {
                LOG.debug("The SQS bean [{}] is not retained across the restart: the bean [{}] it holds received the environment or the context of the stopped application",
                    bean, bound);
                return Decision.REFUSE;
            }
        }
        return Decision.ABSTAIN;
    }

    /**
     * Reads, from the new generation, the definitions that a restart adds or changes, before the context being stopped
     * decides what it retains: a listener of the application among them applies to the next context, which adopts what
     * is retained.
     *
     * @param event The change
     */
    @Override
    public void onApplicationEvent(ClassChangeEvent event) {
        if (event.strategy() != ReloadStrategy.RESTART) {
            return;
        }
        List<BeanDefinition<?>> definitions = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        for (ClassChange change : event.changes()) {
            if (change.kind() == ClassChange.Kind.REMOVED) {
                continue;
            }
            try {
                Class<?> type = Class.forName(change.className(), false, event.newLoader());
                if (BeanDefinitionReference.class.isAssignableFrom(type) && !type.isInterface() && !Modifier.isAbstract(type.getModifiers())) {
                    BeanDefinitionReference<?> reference = (BeanDefinitionReference<?>) type.getDeclaredConstructor().newInstance();
                    definitions.add(reference.load());
                }
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                LOG.debug("Unable to read the changed class [{}]: {}", change.className(), e.getMessage(), e);
                failed.add(change.className());
            }
        }
        synchronized (this) {
            changedDefinitions = List.copyOf(definitions);
            unreadable = List.copyOf(failed);
            listeners = null;
        }
    }

    private synchronized ApplicationListeners listeners() {
        ApplicationListeners found = listeners;
        if (found == null) {
            // read as the context stops, which is when the policy is asked, so that a listener added meanwhile counts,
            // with those the restart adds
            found = new ApplicationListeners(beanContext, isApplicationClass, changedDefinitions, unreadable);
            listeners = found;
        }
        return found;
    }

    /**
     * The first property that a bean the registration holds, directly or through what it holds, reads through
     * {@code @Value} or {@code @Property} outside the prefixes whose change releases it. A configuration bean it holds
     * is read too, but not what it holds, and the properties under its own prefix, which it is bound from, are passed
     * over: the context observes its prefix.
     */
    private @Nullable String propertyNotReleasing(BeanRegistration<?> registration) {
        for (BeanDefinition<?> definition : closure(registration, true)) {
            String ownPrefix = definition.stringValue(ConfigurationReader.class, ConfigurationReader.PREFIX).orElse(null);
            List<AnnotationMetadata> points = new ArrayList<>();
            for (Argument<?> argument : definition.getConstructor().getArguments()) {
                points.add(argument.getAnnotationMetadata());
            }
            for (FieldInjectionPoint<?, ?> field : definition.getInjectedFields()) {
                points.add(field.getAnnotationMetadata());
            }
            for (MethodInjectionPoint<?, ?> method : definition.getInjectedMethods()) {
                points.add(method.getAnnotationMetadata());
                for (Argument<?> argument : method.getArguments()) {
                    points.add(argument.getAnnotationMetadata());
                }
            }
            for (AnnotationMetadata point : points) {
                String property = propertyNotReleasing(point, ownPrefix);
                if (property != null) {
                    return "the bean [" + definition.getBeanType().getName() + "] reads " + property;
                }
            }
        }
        return null;
    }

    private static @Nullable String propertyNotReleasing(AnnotationMetadata point, @Nullable String ownPrefix) {
        String property = point.stringValue(Property.class, "name").orElse(null);
        if (property != null && !isReleasing(property) && !isUnder(property, ownPrefix)) {
            return "the property [" + property + "]";
        }
        String value = point.stringValue(Value.class).orElse(null);
        if (value == null) {
            return null;
        }
        if (value.contains("#{")) {
            return "the expression [" + value + "]";
        }
        Matcher placeholder = PLACEHOLDER.matcher(value);
        while (placeholder.find()) {
            for (String name : placeholderProperties(placeholder.group(1))) {
                if (!isReleasing(name) && !isUnder(name, ownPrefix)) {
                    return "the property [" + name + "]";
                }
            }
        }
        return null;
    }

    /**
     * The properties a placeholder reads, as Micronaut resolves it: in {@code ${a:b:c}} it looks {@code a} up, then
     * {@code b}, and only the last segment is a default value; with a default quoted in backticks, what precedes it is
     * one expression.
     */
    static List<String> placeholderProperties(String placeholder) {
        List<String> properties = new ArrayList<>();
        String rest = placeholder;
        while (rest != null) {
            Matcher escaped = ESCAPED_DEFAULT.matcher(rest);
            String expression;
            String defaultValue = null;
            boolean literal = false;
            if (escaped.find()) {
                expression = escaped.group(1);
                literal = true;
            } else {
                int colon = rest.indexOf(':');
                expression = colon < 0 ? rest : rest.substring(0, colon);
                defaultValue = colon < 0 ? null : rest.substring(colon + 1);
            }
            if (expression != null && !expression.isBlank()) {
                properties.add(expression.trim());
            }
            rest = !literal && defaultValue != null
                && (defaultValue.indexOf(':') > -1 || ESCAPED_DEFAULT.matcher(defaultValue).find()) ? defaultValue : null;
        }
        return properties;
    }

    private static boolean isReleasing(String property) {
        for (String prefix : RELEASING_PREFIXES) {
            if (property.equals(prefix) || property.startsWith(prefix + '.') || property.startsWith(prefix + '[')) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a property is at or under the prefix of a configuration bean, in which a {@code *} stands for any one
     * segment, as it does in the prefix of an {@code @EachProperty}.
     */
    private static boolean isUnder(String property, @Nullable String prefix) {
        if (prefix == null || prefix.isEmpty()) {
            return false;
        }
        StringBuilder pattern = new StringBuilder();
        String[] parts = prefix.split("\\*", -1);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                pattern.append("[^.\\[\\]]+");
            }
            pattern.append(Pattern.quote(parts[i]));
        }
        pattern.append("(?:[.\\[].*)?");
        return Pattern.matches(pattern.toString(), property);
    }

    /**
     * Whether a definition is one this module retains: an SQS connection factory of {@link SqsConfiguration}, or the
     * pool {@link JmsConnectionPoolSQSConnectionFactory} makes from one.
     */
    private static boolean isRetainedHere(BeanDefinition<?> definition) {
        Optional<Class<?>> declaringType = definition.getDeclaringType();
        return declaringType.filter(type -> type == SqsConfiguration.class || type == JmsConnectionPoolSQSConnectionFactory.class).isPresent();
    }

    /**
     * Whether a definition is the connection factory {@link SqsConfiguration} makes from an {@link SqsClientBuilder},
     * which it exposes as a {@link ConnectionFactory} rather than as the {@code SQSConnectionFactory} it makes from a
     * client.
     */
    private static boolean isMadeFromBuilder(BeanDefinition<?> definition) {
        return definition.getBeanType() == ConnectionFactory.class
            && definition.getDeclaringType().filter(type -> type == SqsConfiguration.class).isPresent();
    }

    /**
     * The first bean the registration holds, directly or through what it holds, that received what stops with the
     * context: its environment, or the context itself. A configuration bean is passed over, as the context does: it is
     * not retained with the bean but bound again by the next context.
     */
    private BeanDefinition<?> contextBoundDependency(BeanRegistration<?> registration) {
        for (BeanDefinition<?> definition : closure(registration, false)) {
            if (definition == registration.getBeanDefinition()) {
                continue;
            }
            for (Class<?> required : definition.getRequiredComponents()) {
                if (PropertyResolver.class.isAssignableFrom(required) || BeanLocator.class.isAssignableFrom(required)) {
                    return definition;
                }
            }
        }
        return null;
    }

    /**
     * The definition of the registration and those of the beans it holds, directly or through what it holds, as the
     * dependency graph of the context records them, first the registration. What a configuration bean holds is passed
     * over, as the context does: it is not retained with the bean but bound again by the next context. Without a
     * dependency graph, only the registration.
     *
     * @param registration The registration
     * @param withConfiguration Whether the configuration beans it holds are in it, without what they hold
     */
    private List<BeanDefinition<?>> closure(BeanRegistration<?> registration, boolean withConfiguration) {
        BeanDependencyGraph graph = beanContext instanceof ConfigurableBeanContext configurable ? configurable.findDependencyGraph().orElse(null) : null;
        if (graph == null) {
            return List.of(registration.getBeanDefinition());
        }
        Set<BeanDefinition<?>> visited = new LinkedHashSet<>();
        Deque<BeanDefinition<?>> pending = new ArrayDeque<>();
        pending.add(registration.getBeanDefinition());
        while (!pending.isEmpty()) {
            BeanDefinition<?> definition = pending.poll();
            boolean configuration = definition != registration.getBeanDefinition() && definition.hasStereotype(ConfigurationReader.class);
            if (!visited.contains(definition) && (withConfiguration || !configuration)) {
                visited.add(definition);
                if (!configuration) {
                    pending.addAll(eagerDependencies(graph, definition));
                }
            }
        }
        return List.copyOf(visited);
    }

    private static List<BeanDefinition<?>> eagerDependencies(BeanDependencyGraph graph, BeanDefinition<?> definition) {
        List<BeanDefinition<?>> dependencies = new ArrayList<>();
        for (BeanDependencyGraph.BeanDependency dependency : graph.dependenciesOf(definition)) {
            if (!dependency.lazy()) {
                dependencies.add(dependency.dependency());
            }
        }
        return dependencies;
    }

    private String applicationClassOf(SqsClient client) {
        List<Object> held = new ArrayList<>();
        held.add(client);
        try {
            held.add(client.serviceClientConfiguration().credentialsProvider());
            held.add(client.serviceClientConfiguration().endpointProvider().orElse(null));
            held.add(client.serviceClientConfiguration().authSchemeProvider());
            held.addAll(client.serviceClientConfiguration().authSchemes().values());
            held.addAll(overrides(client.serviceClientConfiguration().overrideConfiguration()));
        } catch (RuntimeException e) {
            // a client of the application that does not expose its configuration
            return client.getClass().getName();
        }
        return applicationClassOf(held);
    }

    /**
     * What the override configuration of a client holds that an application may implement: its execution
     * interceptors, metric publishers, retry strategy and scheduled executor.
     */
    private static List<Object> overrides(ClientOverrideConfiguration configuration) {
        if (configuration == null) {
            return List.of();
        }
        List<Object> overrides = new ArrayList<>(configuration.executionInterceptors());
        overrides.addAll(configuration.metricPublishers());
        configuration.retryStrategy().ifPresent(overrides::add);
        configuration.scheduledExecutorService().ifPresent(overrides::add);
        return overrides;
    }

    private String applicationClassOf(List<Object> held) {
        for (Object object : held) {
            if (object != null && isApplicationClass.test(object.getClass())) {
                return object.getClass().getName();
            }
        }
        return null;
    }

    /**
     * Whether a class was loaded by neither the classloader of the SQS client nor one of its parents.
     */
    private static boolean isApplicationClass(Class<?> type) {
        ClassLoader loader = type.getClassLoader();
        if (loader == null) {
            return false;
        }
        for (ClassLoader sqs = SqsClient.class.getClassLoader(); sqs != null; sqs = sqs.getParent()) {
            if (sqs == loader) {
                return false;
            }
        }
        return true;
    }
}

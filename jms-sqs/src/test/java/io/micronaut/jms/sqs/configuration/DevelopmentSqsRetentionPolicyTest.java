package io.micronaut.jms.sqs.configuration;

import com.amazon.sqs.javamessaging.SQSConnectionFactory;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.ApplicationContextBuilder;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.BeanDefinitionsProvider;
import io.micronaut.context.DefaultBeanDefinitionsProvider;
import io.micronaut.context.reload.BeanRetentionPolicy.Decision;
import io.micronaut.context.reload.ClassChange;
import io.micronaut.context.reload.ClassChangeEvent;
import io.micronaut.context.reload.ReloadStrategy;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.BeanDefinitionReference;
import io.micronaut.jms.pool.JMSConnectionPool;
import jakarta.jms.ConnectionFactory;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.SqsClientBuilder;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The development-only retention policy of the SQS module: it refuses an SQS client that holds a class of the
 * application, and the retained connection factory and pool when what they hold received the environment, as the
 * client micronaut-aws builds does; it abstains otherwise.
 */
class DevelopmentSqsRetentionPolicyTest {

    @Test
    void theConnectionFactoryAndPoolOfAClientThatHoldsNothingOfTheContextAreLeftToTheirRetainAnnotation() {
        try (ApplicationContext context = developmentContext(Map.of("test.sqs.client", "runtime"))) {
            DevelopmentSqsRetentionPolicy policy = context.getBean(DevelopmentSqsRetentionPolicy.class);
            assertEquals(Decision.ABSTAIN, policy.decide(registration(context, context.getBean(SQSConnectionFactory.class))));
            assertEquals(Decision.ABSTAIN, policy.decide(registration(context, context.getBean(JMSConnectionPool.class))));
            assertEquals(Decision.ABSTAIN, policy.decide(registration(context, context.getBean(SqsClient.class))));
        }
    }

    @Test
    void aClientThatHoldsAnApplicationInterceptorIsRefused() {
        try (ApplicationContext context = developmentContext(Map.of("test.sqs.client", "application-interceptor"))) {
            DevelopmentSqsRetentionPolicy policy = context.getBean(DevelopmentSqsRetentionPolicy.class);
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(SqsClient.class))));
        }
    }

    @Test
    void aClientThatHoldsAnApplicationMetricPublisherIsRefused() {
        try (ApplicationContext context = developmentContext(Map.of("test.sqs.client", "application-metric-publisher"))) {
            DevelopmentSqsRetentionPolicy policy = context.getBean(DevelopmentSqsRetentionPolicy.class);
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(SqsClient.class))));
        }
    }

    @Test
    void aBuilderNoListenerOfTheApplicationCustomizesIsLeftToTheContext() {
        try (ApplicationContext context = developmentContext(Map.of("aws.region", "us-east-1"))) {
            DevelopmentSqsRetentionPolicy policy = context.getBean(DevelopmentSqsRetentionPolicy.class);
            assertEquals(Decision.ABSTAIN, policy.decide(registration(context, context.getBean(SqsClientBuilder.class))));
        }
    }

    @Test
    void aBuilderThatAListenerOfTheApplicationCustomizesIsRefusedWithTheClientMadeFromIt() {
        try (ApplicationContext context = developmentContext(Map.of("aws.region", "us-east-1", "test.sqs.builder-listener", true))) {
            BeanRegistration<?> builder = registration(context, context.getBean(SqsClientBuilder.class));
            BeanRegistration<?> client = registration(context, context.getBean(SqsClient.class));
            // the listener of the test is of the runtime classpath
            assertEquals(Decision.ABSTAIN, context.getBean(DevelopmentSqsRetentionPolicy.class).decide(builder));
            // as a class of the application, which a restart replaces, it keeps the builder and the client from being retained
            DevelopmentSqsRetentionPolicy policy = new DevelopmentSqsRetentionPolicy(context, type -> type == ApplicationBuilderListener.class);
            assertEquals(Decision.REFUSE, policy.decide(builder));
            assertEquals(Decision.REFUSE, policy.decide(client));
        }
    }

    @Test
    void aClientMadeWithAPropertyReadOutsideThePrefixesThatReleaseItIsRefusedWithItsConnectionFactoryAndPool() {
        try (ApplicationContext context = developmentContext(Map.of(RawPropertySqsClientFactory.ENDPOINT, "http://localhost:4566"))) {
            DevelopmentSqsRetentionPolicy policy = context.getBean(DevelopmentSqsRetentionPolicy.class);
            // a change of the endpoint would not release them, and they would keep sending to the old one
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(SqsClient.class))));
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(SQSConnectionFactory.class))));
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(JMSConnectionPool.class))));
        }
    }

    @Test
    void aClientMadeFromAConfigurationBeanThatReadsAPropertyOutsideItsPrefixIsRefused() {
        try (ApplicationContext context = developmentContext(Map.of(RawPropertySettingsSqsClientFactory.Settings.PREFIX + ".region", "us-east-1", "test.unrelated.endpoint", "http://localhost:4566"))) {
            DevelopmentSqsRetentionPolicy policy = context.getBean(DevelopmentSqsRetentionPolicy.class);
            // the context observes test.raw-settings, which the region is bound from, but not the endpoint
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(SqsClient.class))));
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(SQSConnectionFactory.class))));
        }
    }

    @Test
    void aClientMadeWithAPlaceholderThatFallsBackToAPropertyOutsideThePrefixesThatReleaseItIsRefused() {
        // aws.region is absent, so the region is read from the fallback, whose change alone would release nothing
        try (ApplicationContext context = developmentContext(Map.of(FallbackPropertySqsClientFactory.ENABLED, true,
            FallbackPropertySqsClientFactory.REGION, "eu-west-1"))) {
            DevelopmentSqsRetentionPolicy policy = context.getBean(DevelopmentSqsRetentionPolicy.class);
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(SqsClient.class))));
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(SQSConnectionFactory.class))));
        }
    }

    @Test
    void everySegmentOfAPlaceholderButTheDefaultValueIsAProperty() {
        assertEquals(List.of("aws.region"), DevelopmentSqsRetentionPolicy.placeholderProperties("${aws.region}"));
        assertEquals(List.of("aws.region"), DevelopmentSqsRetentionPolicy.placeholderProperties("${aws.region:us-east-1}"));
        assertEquals(List.of("aws.region", "custom.region"),
            DevelopmentSqsRetentionPolicy.placeholderProperties("${aws.region:custom.region:us-east-1}"));
        assertEquals(List.of("aws.endpoint"), DevelopmentSqsRetentionPolicy.placeholderProperties("${aws.endpoint:`http://localhost:4566`}"));
        // as Micronaut resolves it, what precedes a quoted default is one expression
        assertEquals(List.of("aws.endpoint:custom.endpoint"),
            DevelopmentSqsRetentionPolicy.placeholderProperties("${aws.endpoint:custom.endpoint:`http://localhost:4566`}"));
    }

    @Test
    void aListenerOfTheBuilderThatIsDisabledForNowMayBeEnabledByTheRestartAndRefusesTheBuilder() {
        // the listener requires test.sqs.builder-listener, which a restart that changes only the configuration may set
        try (ApplicationContext context = developmentContext(Map.of("aws.region", "us-east-1"))) {
            assertFalse(context.containsBean(ApplicationBuilderListener.class));
            DevelopmentSqsRetentionPolicy policy = new DevelopmentSqsRetentionPolicy(context, type -> type == ApplicationBuilderListener.class);
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(SqsClientBuilder.class))));
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(SqsClient.class))));
        }
    }

    @Test
    void aDisabledListenerOfTheBuilderThatOnlyTheProviderOfTheContextSuppliesRefusesTheBuilder() {
        // the provider gives the reference of the listener as a class of its own, which no scan of the classpath finds
        BeanDefinitionsProvider provider = classLoader -> new DefaultBeanDefinitionsProvider().provide(classLoader).stream()
            .map(reference -> reference.getBeanDefinitionName().contains("ApplicationBuilderListener") ? supplied(reference) : reference)
            .toList();
        try (ApplicationContext context = developmentContext(Map.of("aws.region", "us-east-1"), builder -> builder.beanDefinitionsProvider(provider))) {
            // disabled, as test.sqs.builder-listener is not set
            assertFalse(context.containsBean(ApplicationBuilderListener.class));
            DevelopmentSqsRetentionPolicy policy = new DevelopmentSqsRetentionPolicy(context, Proxy::isProxyClass);
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(SqsClientBuilder.class))));
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(SqsClient.class))));
        }
    }

    private static BeanDefinitionReference<?> supplied(BeanDefinitionReference<?> reference) {
        return (BeanDefinitionReference<?>) Proxy.newProxyInstance(DevelopmentSqsRetentionPolicyTest.class.getClassLoader(),
            new Class<?>[]{BeanDefinitionReference.class}, (proxy, method, args) -> {
                try {
                    return method.invoke(reference, args);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            });
    }

    @Test
    void theListenersAreReadFromTheBeanDefinitionsTheContextWasGiven() {
        Predicate<BeanDefinitionReference<?>> listener = reference -> reference.getBeanDefinitionName().contains("ApplicationBuilderListener");
        // a provider of its own, which leaves the listener out, as a classpath scan would not
        try (ApplicationContext context = developmentContext(Map.of("aws.region", "us-east-1"),
            builder -> builder.beanDefinitionsProvider(classLoader -> new DefaultBeanDefinitionsProvider().provide(classLoader).stream()
                .filter(listener.negate()).toList()))) {
            DevelopmentSqsRetentionPolicy policy = new DevelopmentSqsRetentionPolicy(context, type -> type == ApplicationBuilderListener.class);
            assertEquals(Decision.ABSTAIN, policy.decide(registration(context, context.getBean(SqsClientBuilder.class))));
        }
        // and the predicate that narrows the beans of the context
        try (ApplicationContext context = developmentContext(Map.of("aws.region", "us-east-1"),
            builder -> builder.beansPredicate(type -> !(type instanceof BeanDefinitionReference<?> reference && listener.test(reference))))) {
            DevelopmentSqsRetentionPolicy policy = new DevelopmentSqsRetentionPolicy(context, type -> type == ApplicationBuilderListener.class);
            assertEquals(Decision.ABSTAIN, policy.decide(registration(context, context.getBean(SqsClientBuilder.class))));
        }
    }

    @Test
    void aListenerOfTheBuilderThatTheRestartAddsRefusesTheBuilderAndTheClientMadeFromIt() {
        try (ApplicationContext context = developmentContext(Map.of("aws.region", "us-east-1"))) {
            DevelopmentSqsRetentionPolicy policy = new DevelopmentSqsRetentionPolicy(context, type -> false);
            BeanRegistration<?> builder = registration(context, context.getBean(SqsClientBuilder.class));
            BeanRegistration<?> client = registration(context, context.getBean(SqsClient.class));
            // an in-place change is not a restart: nothing is retained
            policy.onApplicationEvent(restart(ReloadStrategy.RELOAD, "io.micronaut.jms.sqs.configuration.$ApplicationBuilderListener$Definition"));
            assertEquals(Decision.ABSTAIN, policy.decide(builder));

            // the definition of the listener, which the context being stopped does not have, comes with the restart
            policy.onApplicationEvent(restart(ReloadStrategy.RESTART, "io.micronaut.jms.sqs.configuration.$ApplicationBuilderListener$Definition",
                "io.micronaut.jms.sqs.configuration.ApplicationBuilderListener"));

            assertEquals(Decision.REFUSE, policy.decide(builder));
            assertEquals(Decision.REFUSE, policy.decide(client));
        }
    }

    @Test
    void aChangedClassThatCannotBeReadMayBeAListenerAndRefusesTheBuilder() {
        try (ApplicationContext context = developmentContext(Map.of("aws.region", "us-east-1"))) {
            DevelopmentSqsRetentionPolicy policy = new DevelopmentSqsRetentionPolicy(context, type -> false);
            BeanRegistration<?> builder = registration(context, context.getBean(SqsClientBuilder.class));

            policy.onApplicationEvent(restart(ReloadStrategy.RESTART, "example.Missing"));

            assertEquals(Decision.REFUSE, policy.decide(builder));
        }
    }

    @Test
    void aRestartThatAddsNoListenerLeavesTheBuilderToTheContext() {
        try (ApplicationContext context = developmentContext(Map.of("aws.region", "us-east-1"))) {
            DevelopmentSqsRetentionPolicy policy = new DevelopmentSqsRetentionPolicy(context, type -> false);

            policy.onApplicationEvent(restart(ReloadStrategy.RESTART, "io.micronaut.jms.sqs.configuration.$TestSqsSettings$Definition"));

            assertEquals(Decision.ABSTAIN, policy.decide(registration(context, context.getBean(SqsClientBuilder.class))));
        }
    }

    @Test
    void theConnectionFactoryMadeFromABuilderIsRefusedSinceItBuildsItsClientsFromIt() {
        try (ApplicationContext context = developmentContext(Map.of("aws.region", "us-east-1"))) {
            DevelopmentSqsRetentionPolicy policy = context.getBean(DevelopmentSqsRetentionPolicy.class);
            BeanDefinition<ConnectionFactory> madeFromBuilder = context.getBeanDefinitions(ConnectionFactory.class).stream()
                .filter(definition -> definition.getBeanType() == ConnectionFactory.class)
                .findFirst()
                .orElseThrow();
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(madeFromBuilder))));
        }
    }

    @Test
    void theConnectionFactoryAndPoolOfTheMicronautAwsClientAreRefusedSinceItsProvidersHoldTheEnvironment() {
        try (ApplicationContext context = developmentContext(Map.of("aws.region", "us-east-1"))) {
            DevelopmentSqsRetentionPolicy policy = context.getBean(DevelopmentSqsRetentionPolicy.class);
            assertEquals(Region.US_EAST_1, context.getBean(SqsClient.class).serviceClientConfiguration().region());
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(SQSConnectionFactory.class))));
            assertEquals(Decision.REFUSE, policy.decide(registration(context, context.getBean(JMSConnectionPool.class))));
            // the client itself holds no class of the application: the context refuses it for the environment
            assertEquals(Decision.ABSTAIN, policy.decide(registration(context, context.getBean(SqsClient.class))));
        }
    }

    @Test
    void outsideDevelopmentModeThereIsNoPolicy() {
        try (ApplicationContext context = ApplicationContext.run(Map.of("micronaut.jms.sqs.enabled", true, "test.sqs.client", "runtime"))) {
            assertFalse(context.containsBean(DevelopmentSqsRetentionPolicy.class));
        }
    }

    private static ApplicationContext developmentContext(Map<String, Object> properties) {
        return developmentContext(properties, builder -> builder);
    }

    private static ApplicationContext developmentContext(Map<String, Object> properties,
                                                         UnaryOperator<ApplicationContextBuilder> customizer) {
        Map<String, Object> all = new HashMap<>(properties);
        all.put("micronaut.dev.enabled", true);
        all.put("micronaut.jms.sqs.enabled", true);
        return customizer.apply(ApplicationContext.builder()
            .properties(all)
            .beanDependencyTrackingEnabled(true))
            .start();
    }

    private static ClassChangeEvent restart(ReloadStrategy strategy, String... classNames) {
        List<ClassChange> changes = Arrays.stream(classNames).map(name -> new ClassChange(name, ClassChange.Kind.ADDED)).toList();
        return new ClassChangeEvent(DevelopmentSqsRetentionPolicyTest.class, Set.of(), DevelopmentSqsRetentionPolicyTest.class.getClassLoader(), changes, strategy);
    }

    private static BeanRegistration<?> registration(ApplicationContext context, Object bean) {
        return context.findBeanRegistration(bean).orElseThrow();
    }
}

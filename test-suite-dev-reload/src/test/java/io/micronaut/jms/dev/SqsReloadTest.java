package io.micronaut.jms.dev;

import com.amazon.sqs.javamessaging.ProviderConfiguration;
import com.amazon.sqs.javamessaging.SQSConnectionFactory;
import io.micronaut.aws.sdk.v2.service.sqs.SqsClientFactory;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Retain;
import io.micronaut.context.reload.ClassChange;
import io.micronaut.context.reload.ClassChangeEvent;
import io.micronaut.context.reload.ReloadStrategy;
import io.micronaut.dev.tck.ReloadHarness;
import io.micronaut.dev.tck.ReloadTck;
import io.micronaut.jms.pool.JMSConnectionPool;
import jakarta.jms.Connection;
import jakarta.jms.MessageProducer;
import jakarta.jms.Session;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledIf;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.localstack.LocalStackContainer;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.SqsClientBuilder;
import software.amazon.awssdk.services.sqs.model.CreateQueueRequest;

import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs an application with an SQS listener through the development runtime, against LocalStack, and edits the
 * listener. A change applied in place restarts the listeners on the new listener. A restart stops the listeners of
 * the retired generation as its context stops, and the new generation consumes: with a client that holds nothing of
 * the context, the connection factory and the pool are retained. With the client micronaut-aws builds, they are
 * retained with it when micronaut-aws has development support, whose credentials and region chains copy the
 * {@code aws} configuration; without it, its providers read the environment, so they are made again. Nothing of the
 * retired generation stays reachable.
 *
 * <p>The build resolves a micronaut-aws with development support with {@code -PdevReloadAwsVersion}.</p>
 */
class SqsReloadTest {

    private static final String LISTENER = """
        package example;

        import io.micronaut.jms.annotations.JMSListener;
        import io.micronaut.jms.annotations.Queue;
        import io.micronaut.messaging.annotation.MessageBody;

        import java.util.List;
        import java.util.concurrent.CopyOnWriteArrayList;

        @JMSListener("sqsJmsConnectionFactory")
        public class Listener {
            private final List<String> received = new CopyOnWriteArrayList<>();

            @Queue("%s")
            public void receive(@MessageBody String value) {
                received.add("%s " + value);
            }

            public List<String> received() {
                return received;
            }
        }
        """;

    private static final String BUILDER_LISTENER = """
        package example;

        import io.micronaut.context.event.BeanCreatedEvent;
        import io.micronaut.context.event.BeanCreatedEventListener;
        import jakarta.inject.Singleton;
        import software.amazon.awssdk.services.sqs.SqsClientBuilder;

        @Singleton
        public class BuilderListener implements BeanCreatedEventListener<SqsClientBuilder> {
            @Override
            public SqsClientBuilder onCreated(BeanCreatedEvent<SqsClientBuilder> event) {
                return event.getBean().overrideConfiguration(configuration -> configuration.putHeader("x-application", "listener"));
            }
        }
        """;

    @TempDir
    Path project;

    @Test
    void aRestartKeepsTheConnectionFactoryAndPoolOfAClientThatHoldsNothingOfTheContext() throws Exception {
        String queue = "dev-reload-retained";
        LocalStackContainer localStack = LocalStackSqs.container();
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put("micronaut.jms.sqs.enabled", "true");
        properties.put(RuntimeSqsClientFactory.ENDPOINT, localStack.getEndpoint().toString());
        properties.put("dev-reload.sqs.region", localStack.getRegion());
        properties.put("dev-reload.sqs.access-key", localStack.getAccessKey());
        properties.put("dev-reload.sqs.secret-key", localStack.getSecretKey());
        try (SqsClient client = LocalStackSqs.client();
             Connection connection = producerConnection(client, queue);
             Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
             MessageProducer producer = session.createProducer(session.createQueue(queue));
             ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            properties.forEach(harness::property);
            harness.source("example.Listener", LISTENER.formatted(queue, "first"));
            harness.start();

            send(session, producer, "one");
            awaitTrue("the first generation receives", () -> received(harness.context()).contains("first one"));

            // the listener class changed in place: the listeners are restarted on a new listener bean
            Object listener = listener(harness.context());
            changedInPlace(harness, "example.Listener");
            assertNotSame(listener, listener(harness.context()));
            listener = null;
            send(session, producer, "in-place");
            awaitTrue("the new listener receives", () -> received(harness.context()).contains("first in-place"));

            JMSConnectionPool pool = harness.context().getBean(JMSConnectionPool.class);
            SQSConnectionFactory factory = harness.context().getBean(SQSConnectionFactory.class);

            harness.source("example.Listener", LISTENER.formatted(queue, "second"));
            long reloadStart = System.nanoTime();
            harness.reload();
            assertEquals(2, harness.generation());

            ReloadTck.assertRetained(harness, pool);
            ReloadTck.assertRetained(harness, factory);
            assertSame(pool, harness.context().getBean(JMSConnectionPool.class));
            pool = null;
            factory = null;

            for (int i = 0; i < 3; i++) {
                String value = "two-" + i;
                send(session, producer, value);
                awaitTrue("the second generation receives " + value, () -> received(harness.context()).contains("second " + value));
            }
            System.out.println("The second generation received three messages " + Duration.ofNanos(System.nanoTime() - reloadStart).toMillis() + " ms after the reload started");
            assertFalse(received(harness.context()).stream().anyMatch(value -> value.startsWith("first")));

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    void aRestartThatChangesTheEndpointOfTheClientMakesTheClientAndItsConnectionFactoryAndPoolAgain() throws Exception {
        String queue = "dev-reload-endpoint";
        LocalStackContainer localStack = LocalStackSqs.container();
        URI endpoint = localStack.getEndpoint();
        // the same LocalStack, named otherwise, through the Docker host the tests reach it on
        URI otherEndpoint = otherNameOf(endpoint);
        try (SqsClient client = LocalStackSqs.client();
             Connection connection = producerConnection(client, queue);
             Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
             MessageProducer producer = session.createProducer(session.createQueue(queue));
             ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            runtimeClientProperties(localStack, endpoint).forEach(harness::property);
            harness.source("example.Listener", LISTENER.formatted(queue, "first"));
            harness.start();
            send(session, producer, "one");
            awaitTrue("the first generation receives", () -> received(harness.context()).contains("first one"));
            SqsClient sqs = harness.context().getBean(SqsClient.class);
            SQSConnectionFactory factory = harness.context().getBean(SQSConnectionFactory.class);
            JMSConnectionPool pool = harness.context().getBean(JMSConnectionPool.class);

            StringBuilder changed = new StringBuilder();
            runtimeClientProperties(localStack, otherEndpoint).forEach((key, value) -> changed.append(key).append('=').append(value).append('\n'));
            harness.resource("application.properties", changed.toString());
            harness.source("example.Listener", LISTENER.formatted(queue, "second"));
            harness.reload();
            assertEquals(2, harness.generation());

            SqsClient current = harness.context().getBean(SqsClient.class);
            assertNotSame(sqs, current, "a client built with the old endpoint keeps sending to it");
            assertEquals(otherEndpoint, current.serviceClientConfiguration().endpointOverride().orElseThrow());
            assertNotSame(factory, harness.context().getBean(SQSConnectionFactory.class));
            assertNotSame(pool, harness.context().getBean(JMSConnectionPool.class));
            sqs = null;
            current = null;
            factory = null;
            pool = null;

            send(session, producer, "two");
            awaitTrue("the second generation receives", () -> received(harness.context()).contains("second two"));

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    void aRestartThatAddsAListenerOfTheBuilderMakesTheClientAgainWithIt() throws Exception {
        String queue = "dev-reload-builder-listener";
        LocalStackContainer localStack = LocalStackSqs.container();
        try (SqsClient client = LocalStackSqs.client();
             Connection connection = producerConnection(client, queue);
             Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
             MessageProducer producer = session.createProducer(session.createQueue(queue));
             ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            runtimeClientProperties(localStack, localStack.getEndpoint()).forEach(harness::property);
            harness.source("example.Listener", LISTENER.formatted(queue, "first"));
            harness.start();
            send(session, producer, "one");
            awaitTrue("the first generation receives", () -> received(harness.context()).contains("first one"));
            SqsClient sqs = harness.context().getBean(SqsClient.class);
            SQSConnectionFactory factory = harness.context().getBean(SQSConnectionFactory.class);

            harness.source("example.BuilderListener", BUILDER_LISTENER);
            harness.source("example.Listener", LISTENER.formatted(queue, "second"));
            harness.reload();
            assertEquals(2, harness.generation());

            SqsClient current = harness.context().getBean(SqsClient.class);
            assertNotSame(sqs, current, "the client built before the listener existed does not have what it gives");
            assertEquals(List.of("listener"),
                current.serviceClientConfiguration().overrideConfiguration().headers().get("x-application"));
            assertNotSame(factory, harness.context().getBean(SQSConnectionFactory.class));
            sqs = null;
            current = null;
            factory = null;

            send(session, producer, "two");
            awaitTrue("the second generation receives", () -> received(harness.context()).contains("second two"));

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    @EnabledIf("awsDevelopmentSupport")
    void aRestartKeepsTheMicronautAwsClientWithItsConnectionFactoryAndPoolWhenMicronautAwsHasDevelopmentSupport() throws Exception {
        String queue = "dev-reload-aws-retained";
        try (SqsClient client = LocalStackSqs.client();
             Connection connection = producerConnection(client, queue);
             Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
             MessageProducer producer = session.createProducer(session.createQueue(queue));
             ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            awsProperties().forEach(harness::property);
            harness.source("example.Listener", LISTENER.formatted(queue, "first"));
            harness.start();

            send(session, producer, "one");
            awaitTrue("the first generation receives", () -> received(harness.context()).contains("first one"));
            SqsClient sqs = harness.context().getBean(SqsClient.class);
            SQSConnectionFactory factory = harness.context().getBean(SQSConnectionFactory.class);
            JMSConnectionPool pool = harness.context().getBean(JMSConnectionPool.class);

            harness.source("example.Listener", LISTENER.formatted(queue, "second"));
            harness.reload();
            assertEquals(2, harness.generation());

            ReloadTck.assertRetained(harness, sqs);
            ReloadTck.assertRetained(harness, factory);
            ReloadTck.assertRetained(harness, pool);
            assertSame(sqs, harness.context().getBean(SqsClient.class));
            assertSame(factory, harness.context().getBean(SQSConnectionFactory.class));
            assertSame(pool, harness.context().getBean(JMSConnectionPool.class));
            sqs = null;
            factory = null;
            pool = null;

            send(session, producer, "two");
            awaitTrue("the second generation receives", () -> received(harness.context()).contains("second two"));
            assertFalse(received(harness.context()).stream().anyMatch(value -> value.startsWith("first")));

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    @Test
    @DisabledIf("awsDevelopmentSupport")
    void aRestartMakesTheConnectionFactoryOfTheMicronautAwsClientAgainWithoutItsDevelopmentSupport() throws Exception {
        String queue = "dev-reload-aws";
        Map<String, String> properties = awsProperties();
        try (SqsClient client = LocalStackSqs.client();
             Connection connection = producerConnection(client, queue);
             Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
             MessageProducer producer = session.createProducer(session.createQueue(queue));
             ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            properties.forEach(harness::property);
            harness.source("example.Listener", LISTENER.formatted(queue, "first"));
            harness.start();

            send(session, producer, "one");
            awaitTrue("the first generation receives", () -> received(harness.context()).contains("first one"));
            SQSConnectionFactory factory = harness.context().getBean(SQSConnectionFactory.class);

            harness.source("example.Listener", LISTENER.formatted(queue, "second"));
            harness.reload();
            assertEquals(2, harness.generation());
            assertNotSame(factory, harness.context().getBean(SQSConnectionFactory.class),
                "the providers of micronaut-aws read the environment of the stopped context: the factory is made again");
            factory = null;

            send(session, producer, "two");
            awaitTrue("the second generation receives", () -> received(harness.context()).contains("second two"));
            assertFalse(received(harness.context()).stream().anyMatch(value -> value.startsWith("first")));

            ReloadTck.assertRetiredGenerationsCollected(harness);
        }
    }

    /**
     * Whether micronaut-aws has development support: its SQS client factory then marks the client it builds
     * {@link Retain retained}, and its credentials and region chains copy the {@code aws} configuration.
     */
    static boolean awsDevelopmentSupport() {
        try {
            return SqsClientFactory.class.getMethod("syncClient", SqsClientBuilder.class).isAnnotationPresent(Retain.class);
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    /**
     * The configuration of an application whose SQS client {@link RuntimeSqsClientFactory} builds, which the harness
     * writes to {@code application.properties}, where a restart sees it change.
     */
    private static Map<String, String> runtimeClientProperties(LocalStackContainer localStack, URI endpoint) {
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put("micronaut.jms.sqs.enabled", "true");
        properties.put(RuntimeSqsClientFactory.ENDPOINT, endpoint.toString());
        properties.put("dev-reload.sqs.region", localStack.getRegion());
        properties.put("dev-reload.sqs.access-key", localStack.getAccessKey());
        properties.put("dev-reload.sqs.secret-key", localStack.getSecretKey());
        return properties;
    }

    private static Map<String, String> awsProperties() {
        LocalStackContainer localStack = LocalStackSqs.container();
        Map<String, String> properties = new LinkedHashMap<>();
        properties.put("micronaut.jms.sqs.enabled", "true");
        properties.put("aws.region", localStack.getRegion());
        properties.put("aws.access-key-id", localStack.getAccessKey());
        properties.put("aws.secret-key", localStack.getSecretKey());
        properties.put("aws.services.sqs.endpoint-override", localStack.getEndpoint().toString());
        return properties;
    }

    private static Connection producerConnection(SqsClient client, String queue) throws Exception {
        client.createQueue(CreateQueueRequest.builder().queueName(queue).build());
        Connection connection = new SQSConnectionFactory(new ProviderConfiguration(), client).createConnection();
        connection.start();
        return connection;
    }

    /**
     * The endpoint with its host named otherwise: by its address when it is named, or by its name when it is an
     * address, so that both reach the same Docker host, local or remote.
     */
    private static URI otherNameOf(URI endpoint) throws Exception {
        String host = endpoint.getHost();
        InetAddress address = InetAddress.getByName(host);
        for (String other : List.of(address.getHostAddress(), address.getCanonicalHostName())) {
            if (!other.equalsIgnoreCase(host)) {
                String named = other.contains(":") ? "[" + other + "]" : other;
                return new URI(endpoint.getScheme(), null, named, endpoint.getPort(), endpoint.getPath(), null, null);
            }
        }
        Assumptions.abort("The Docker host " + host + " has no other name to change the endpoint to");
        return endpoint;
    }

    private static void send(Session session, MessageProducer producer, String value) throws Exception {
        producer.send(session.createTextMessage(value));
    }

    private static void changedInPlace(ReloadHarness harness, String className) {
        ApplicationContext context = harness.context();
        context.publishEvent(new ClassChangeEvent(SqsReloadTest.class, Set.of(), context.getClassLoader(),
            List.of(new ClassChange(className, ClassChange.Kind.MODIFIED)), ReloadStrategy.RELOAD));
    }

    private static void awaitTrue(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting until " + what);
            }
            Thread.sleep(100);
        }
    }

    private static Object listener(ApplicationContext context) {
        return context.getBean(type(context, "example.Listener"));
    }

    @SuppressWarnings("unchecked")
    private static List<String> received(ApplicationContext context) {
        try {
            return (List<String>) type(context, "example.Listener").getMethod("received").invoke(listener(context));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("Cannot read what the listener received", e);
        }
    }

    private static Class<?> type(ApplicationContext context, String className) {
        try {
            return Class.forName(className, true, context.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new AssertionError(className + " is not in the application", e);
        }
    }
}

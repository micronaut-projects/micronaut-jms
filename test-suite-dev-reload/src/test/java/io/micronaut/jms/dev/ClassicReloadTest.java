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

import io.micronaut.dev.tck.ReloadHarness;
import io.micronaut.jms.pool.JMSConnectionPool;
import io.micronaut.jms.pool.PooledObject;
import jakarta.jms.Connection;
import org.apache.activemq.ActiveMQConnection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runs an application with a JMS listener through the development runtime, against an ActiveMQ "Classic" broker,
 * whose connection factory does not close the connections it created. A restart keeps the pool and its connections
 * open; a change under {@code micronaut.jms} releases the pool, which closes its connections, the idle ones and the
 * ones it lent, so that they do not outlive it.
 */
class ClassicReloadTest {

    private static final String LISTENER = """
        package example;

        import io.micronaut.jms.annotations.JMSListener;
        import io.micronaut.jms.annotations.Queue;
        import io.micronaut.messaging.annotation.MessageBody;

        import java.util.List;
        import java.util.concurrent.CopyOnWriteArrayList;

        @JMSListener("activeMqConnectionFactory")
        public class Listener {
            private final List<String> received = new CopyOnWriteArrayList<>();

            @Queue("dev-reload-classic")
            public void receive(@MessageBody String value) {
                received.add("%s " + value);
            }
        }
        """;

    @TempDir
    Path project;

    @Test
    void aRestartKeepsThePoolConnectionsOpenAndAChangeUnderTheJmsPrefixClosesThem() throws Exception {
        Map<String, String> properties = ClassicBroker.properties();
        try (ReloadHarness harness = ReloadHarness.inDirectory(project)) {
            properties.forEach(harness::property);
            harness.source("example.Listener", LISTENER.formatted("first"));
            harness.start();
            JMSConnectionPool pool = harness.context().getBean(JMSConnectionPool.class);

            // a connection lent, as to a listener, and one given back, idle in the pool
            Connection lent = pool.createConnection();
            Connection given = pool.createConnection();
            ActiveMQConnection lentConnection = physical(lent);
            ActiveMQConnection idleConnection = physical(given);
            given.close();

            // a restart: the pool is retained, with its connections open
            harness.source("example.Listener", LISTENER.formatted("second"));
            harness.reload();
            assertEquals(2, harness.generation());
            assertSame(pool, harness.context().getBean(JMSConnectionPool.class));
            assertFalse(lentConnection.isClosed(), "a retained pool keeps the connection it lent open");
            assertFalse(idleConnection.isClosed(), "a retained pool keeps its idle connection open");

            // a change under micronaut.jms releases the pool, together with a class, so the application restarts
            StringBuilder changed = new StringBuilder();
            properties.forEach((key, value) -> changed.append(key).append('=').append(value).append('\n'));
            changed.append("micronaut.jms.max-pool-size=5\n");
            harness.resource("application.properties", changed.toString());
            harness.source("example.Listener", LISTENER.formatted("third"));
            harness.reload();
            assertEquals(3, harness.generation());
            assertNotSame(pool, harness.context().getBean(JMSConnectionPool.class), "a change under micronaut.jms releases the pool");
            assertTrue(lentConnection.isClosed(), "the released pool closed the connection it lent");
            assertTrue(idleConnection.isClosed(), "the released pool closed its idle connection");
        }
    }

    private static ActiveMQConnection physical(Connection connection) {
        return (ActiveMQConnection) ((PooledObject<?>) connection).get();
    }
}

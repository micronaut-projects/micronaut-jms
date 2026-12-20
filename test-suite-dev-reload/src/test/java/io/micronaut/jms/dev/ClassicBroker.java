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

import org.apache.activemq.broker.BrokerService;

import java.util.Map;

/**
 * One embedded ActiveMQ "Classic" broker for the tests of the module, listening on a free port.
 */
final class ClassicBroker {

    private static BrokerService broker;

    private ClassicBroker() {
    }

    static synchronized Map<String, String> properties() throws Exception {
        if (broker == null) {
            BrokerService started = new BrokerService();
            started.setBrokerName("dev-reload-classic");
            started.setPersistent(false);
            started.setUseJmx(false);
            started.addConnector("tcp://127.0.0.1:0");
            started.start();
            started.waitUntilStarted();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    started.stop();
                } catch (Exception e) {
                    // the JVM exits
                }
            }));
            broker = started;
        }
        return Map.of(
            "micronaut.jms.activemq.classic.enabled", "true",
            "micronaut.jms.activemq.classic.connection-string", broker.getTransportConnectors().get(0).getPublishableConnectString(),
            // required by the configuration; the embedded broker authenticates no one
            "micronaut.jms.activemq.classic.username", "classic",
            "micronaut.jms.activemq.classic.password", "classic"
        );
    }
}

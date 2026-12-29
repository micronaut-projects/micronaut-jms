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

import io.micronaut.context.env.DevelopmentActive;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.core.annotation.Internal;
import io.micronaut.jms.pool.JMSConnectionPool;
import jakarta.inject.Singleton;

/**
 * Takes the exception listeners that the stopped application set on the connections of a connection pool retained
 * across a development restart off them, as the next application context adopts the pool: a borrower may set one on
 * the connection it borrowed and give the connection back without removing it, and the retained pool would otherwise
 * keep calling it, and keep the stopped application reachable. The adopting context runs its listeners on every bean
 * it adopts, as on one it creates; on a new pool this changes nothing. It exists only in development mode, so nothing
 * of it is on the path of a message.
 *
 * @author graemerocher
 * @since 5.3.0
 */
@Internal
@Singleton
@DevelopmentActive
final class DevelopmentConnectionPoolListener implements BeanCreatedEventListener<JMSConnectionPool> {

    @Override
    public JMSConnectionPool onCreated(BeanCreatedEvent<JMSConnectionPool> event) {
        JMSConnectionPool pool = event.getBean();
        pool.restoreProviderExceptionListeners();
        return pool;
    }
}

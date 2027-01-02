/*
 * Copyright 2017-2027 original authors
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

import io.micronaut.messaging.exceptions.MessageListenerException;
import org.jspecify.annotations.Nullable;

import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;

/**
 * The results of listener methods, which an asynchronous one returns as a {@link CompletionStage}.
 */
final class ListenerResults {

    private ListenerResults() {
    }

    /**
     * Waits for an asynchronous listener on the thread that delivers the message. A JMS session can only be used by one
     * thread at a time, so the message has to be acknowledged, and the session committed, on that thread. A stage that
     * fails throws its exception, as the listener would.
     *
     * @param result The value that the listener returned
     */
    static void await(@Nullable Object result) {
        if (!(result instanceof CompletionStage<?> stage)) {
            return;
        }
        try {
            stage.toCompletableFuture().get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MessageListenerException("Interrupted while waiting for the listener to complete", e);
        } catch (ExecutionException e) {
            throw ListenerResults.<RuntimeException>unchecked(e.getCause());
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> T unchecked(Throwable failure) throws T {
        throw (T) failure;
    }
}

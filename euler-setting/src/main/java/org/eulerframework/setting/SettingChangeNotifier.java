/*
 * Copyright 2013-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.eulerframework.setting;

import java.util.function.BiConsumer;

/**
 * Pluggable cache-invalidation notification SPI for {@link DefaultSettingService}.
 *
 * <p>Out of the box, {@link LocalSettingChangeNotifier} notifies local-JVM
 * subscribers immediately while peer nodes converge via Guava
 * {@code expireAfterWrite} TTL. Distributed deployments desiring sub-second
 * convergence can register a custom {@code SettingChangeNotifier} (for example
 * over Redis Pub/Sub or a message bus) without altering {@link SettingStore}
 * or domain callers.
 */
public interface SettingChangeNotifier {

    /**
     * Registers a callback invoked with {@code (namespace, key)} whenever a
     * setting is created, updated, or deleted.
     */
    void subscribe(BiConsumer<String, String> listener);

    /**
     * Publishes a change notification for {@code (namespace, key)}.
     */
    void publishChange(String namespace, String key);
}

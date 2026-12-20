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

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;

/**
 * Default in-process {@link SettingChangeNotifier} that dispatches invalidation
 * callbacks synchronously within the current JVM while relying on Guava
 * {@code expireAfterWrite} TTL for peer-node cache convergence.
 */
public class LocalSettingChangeNotifier implements SettingChangeNotifier {

    private final List<BiConsumer<String, String>> listeners = new CopyOnWriteArrayList<>();

    @Override
    public void subscribe(BiConsumer<String, String> listener) {
        this.listeners.add(Objects.requireNonNull(listener, "listener must not be null"));
    }

    @Override
    public void publishChange(String namespace, String key) {
        SettingId.validateNamespace(namespace);
        SettingId.validateKey(key);
        for (BiConsumer<String, String> listener : this.listeners) {
            listener.accept(namespace, key);
        }
    }
}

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

import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Thread-safe in-memory {@link SettingStore} backed by a
 * {@link ConcurrentHashMap}, suitable for tests and lightweight deployments
 * without external storage.
 */
public class InMemorySettingStore implements SettingStore {

    private final ConcurrentMap<SettingId, SettingEntry> store = new ConcurrentHashMap<>();

    @Override
    public @Nullable SettingEntry find(String namespace, String key) {
        return this.store.get(new SettingId(namespace, key));
    }

    @Override
    public List<SettingEntry> findByNamespace(String namespace) {
        SettingId.validateNamespace(namespace);
        return this.store.values().stream()
                .filter(entry -> entry.namespace().equals(namespace))
                .sorted(Comparator.comparing(SettingEntry::key))
                .toList();
    }

    @Override
    public boolean putIfAbsent(String namespace, String key, String rawValue) {
        Assert.notNull(rawValue, "rawValue must not be null");
        SettingId id = new SettingId(namespace, key);
        SettingEntry candidate = new SettingEntry(namespace, key, rawValue);
        return this.store.putIfAbsent(id, candidate) == null;
    }

    @Override
    public SettingEntry put(String namespace, String key, String rawValue) {
        Assert.notNull(rawValue, "rawValue must not be null");
        SettingId id = new SettingId(namespace, key);
        SettingEntry updated = new SettingEntry(namespace, key, rawValue);
        this.store.put(id, updated);
        return updated;
    }

    @Override
    public boolean delete(String namespace, String key) {
        return this.store.remove(new SettingId(namespace, key)) != null;
    }
}

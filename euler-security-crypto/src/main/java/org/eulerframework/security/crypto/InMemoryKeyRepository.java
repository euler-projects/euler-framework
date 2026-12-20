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
package org.eulerframework.security.crypto;

import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * In-memory {@link KeyRepository} enforcing globally unique {@code kid}s across
 * all algorithms.
 *
 * <p>Keys with {@link KeyStatus#DISABLED} may be registered in the repository
 * (mirroring persistent store behavior) and are rejected by {@link #getKey(String)}.
 */
public final class InMemoryKeyRepository implements KeyRepository {

    private final Map<String, KeyEntry> byKid;

    public InMemoryKeyRepository(@Nullable Collection<KeyEntry> initialEntries) {
        Builder builder = builder();
        if (!CollectionUtils.isEmpty(initialEntries)) {
            for (KeyEntry entry : initialEntries) {
                builder.addKey(entry);
            }
        }
        this.byKid = builder.build().byKid;
    }

    private InMemoryKeyRepository(Map<String, KeyEntry> byKid) {
        this.byKid = byKid;
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public KeyEntry getKey(String kid) {
        Assert.hasText(kid, "kid must not be blank");
        KeyEntry entry = this.byKid.get(kid);
        if (entry == null) {
            throw new IllegalStateException("No key registered with kid '" + kid + "'");
        }
        if (entry.status() != KeyStatus.ACTIVE) {
            throw new IllegalStateException("Key '" + kid + "' (algorithm '"
                    + entry.alg() + "') is " + entry.status());
        }
        return entry;
    }

    private static String normalize(String alg) {
        return alg.toUpperCase(Locale.ROOT);
    }

    /** Builder for {@link InMemoryKeyRepository}. */
    public static final class Builder {

        private final Map<String, KeyEntry> byKid = new LinkedHashMap<>();

        private Builder() {
        }

        /** Registers a pre-built {@link KeyEntry} preserving its {@code status}. */
        public Builder addKey(KeyEntry entry) {
            Objects.requireNonNull(entry, "entry must not be null");
            return addKey(entry.alg(), entry.kid(), entry.material(), entry.status());
        }

        /** Registers an {@link KeyStatus#ACTIVE} key. */
        public Builder addKey(String alg, String kid, byte[] material) {
            return addKey(alg, kid, material, KeyStatus.ACTIVE);
        }

        /** Registers a key with explicit {@link KeyStatus}. */
        public Builder addKey(String alg, String kid, byte[] material, KeyStatus status) {
            Assert.hasText(alg, "alg must not be blank");
            Assert.hasText(kid, "kid must not be blank");
            Assert.notNull(material, "material must not be null");
            if (material.length == 0) {
                throw new IllegalArgumentException("material must not be empty");
            }
            Objects.requireNonNull(status, "status must not be null");
            String canonicalAlg = normalize(alg);
            KeyEntry existing = this.byKid.get(kid);
            if (existing != null) {
                throw new KeyAlreadyExistsException(kid, existing.alg());
            }
            this.byKid.put(kid, new KeyEntry(canonicalAlg, kid, material, status));
            return this;
        }

        public InMemoryKeyRepository build() {
            return new InMemoryKeyRepository(Map.copyOf(this.byKid));
        }
    }
}

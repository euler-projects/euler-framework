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
 * all algorithms, while supporting multiple {@link KeyStatus#ACTIVE} keys per
 * algorithm and at most one {@code primary} write key per algorithm.
 *
 * <p>Keys with {@link KeyStatus#DISABLED} cannot be {@code primary} and are
 * rejected by {@link #getKey(String)}.
 */
public final class InMemoryKeyRepository implements KeyRepository {

    private final Map<String, KeyEntry> byKid;
    private final Map<String, KeyEntry> primaryByAlg;

    public InMemoryKeyRepository(@Nullable Collection<KeyEntry> initialEntries) {
        Builder builder = builder();
        if (!CollectionUtils.isEmpty(initialEntries)) {
            for (KeyEntry entry : initialEntries) {
                builder.addKey(entry);
            }
        }
        InMemoryKeyRepository built = builder.buildForEntries();
        this.byKid = built.byKid;
        this.primaryByAlg = built.primaryByAlg;
    }

    private InMemoryKeyRepository(Map<String, KeyEntry> byKid,
                                  Map<String, KeyEntry> primaryByAlg) {
        this.byKid = byKid;
        this.primaryByAlg = primaryByAlg;
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public KeyEntry getPrimaryKey(String alg) {
        Assert.hasText(alg, "alg must not be blank");
        KeyEntry primary = this.primaryByAlg.get(normalize(alg));
        if (primary == null) {
            throw new IllegalStateException("No primary key registered for algorithm '" + alg + "'");
        }
        return primary;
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

        private record RawSpec(String alg, String kid, byte[] material, KeyStatus status, boolean explicitPrimary) {
        }

        private final Map<String, RawSpec> byKid = new LinkedHashMap<>();
        private final Map<String, String> primaryKidByAlg = new LinkedHashMap<>();

        private Builder() {
        }

        /**
         * Designates {@code kid} as the primary key for {@code alg}. Can be
         * called before or after {@link #addKey(String, String, byte[])};
         * validated at {@link #build()} time.
         */
        public Builder primaryKid(String alg, String kid) {
            Assert.hasText(alg, "alg must not be blank");
            Assert.hasText(kid, "primaryKid must not be blank");
            String canonicalAlg = normalize(alg);
            String existingPrimary = this.primaryKidByAlg.get(canonicalAlg);
            if (existingPrimary != null && !existingPrimary.equals(kid)) {
                throw new PrimaryKeyAlreadyExistsException(canonicalAlg, existingPrimary);
            }
            this.primaryKidByAlg.put(canonicalAlg, kid);
            return this;
        }

        /** Registers a pre-built {@link KeyEntry} preserving its {@code status} and {@code primary} flag. */
        public Builder addKey(KeyEntry entry) {
            Objects.requireNonNull(entry, "entry must not be null");
            return addKey(entry.alg(), entry.kid(), entry.material(), entry.status(), entry.primary());
        }

        /** Registers an {@link KeyStatus#ACTIVE} key whose primary status is governed by {@link #primaryKid}. */
        public Builder addKey(String alg, String kid, byte[] material) {
            return addKey(alg, kid, material, KeyStatus.ACTIVE, false);
        }

        /** Registers a key with explicit {@link KeyStatus} and {@code primary} flag. */
        public Builder addKey(String alg, String kid, byte[] material, KeyStatus status, boolean primary) {
            Assert.hasText(alg, "alg must not be blank");
            Assert.hasText(kid, "kid must not be blank");
            Assert.notNull(material, "material must not be null");
            if (material.length == 0) {
                throw new IllegalArgumentException("material must not be empty");
            }
            Objects.requireNonNull(status, "status must not be null");
            if (primary && status != KeyStatus.ACTIVE) {
                throw new IllegalArgumentException("A primary key must have ACTIVE status, got " + status);
            }
            String canonicalAlg = normalize(alg);
            RawSpec existing = this.byKid.get(kid);
            if (existing != null) {
                throw new KeyAlreadyExistsException(kid, existing.alg());
            }
            this.byKid.put(kid, new RawSpec(canonicalAlg, kid, material, status, primary));
            if (primary) {
                primaryKid(canonicalAlg, kid);
            }
            return this;
        }

        public InMemoryKeyRepository build() {
            return buildInternal(true);
        }

        private InMemoryKeyRepository buildForEntries() {
            return buildInternal(false);
        }

        private InMemoryKeyRepository buildInternal(boolean requirePrimaryPerAlg) {
            for (Map.Entry<String, String> pe : this.primaryKidByAlg.entrySet()) {
                String alg = pe.getKey();
                String primaryKid = pe.getValue();
                RawSpec spec = this.byKid.get(primaryKid);
                if (spec == null || !spec.alg().equals(alg)) {
                    throw new IllegalStateException("Algorithm '" + alg + "' primaryKid '"
                            + primaryKid + "' does not match any registered key for that algorithm");
                }
            }

            Map<String, KeyEntry> resolvedByKid = new LinkedHashMap<>();
            Map<String, KeyEntry> primaryByAlg = new LinkedHashMap<>();
            Map<String, Boolean> seenAlgorithms = new LinkedHashMap<>();

            for (RawSpec spec : this.byKid.values()) {
                String alg = spec.alg();
                String kid = spec.kid();
                seenAlgorithms.put(alg, Boolean.TRUE);
                String algPrimaryKid = this.primaryKidByAlg.get(alg);
                boolean isPrimary = kid.equals(algPrimaryKid) || spec.explicitPrimary();
                if (isPrimary && spec.status() != KeyStatus.ACTIVE) {
                    throw new IllegalStateException("Algorithm '" + alg + "' primaryKid '"
                            + kid + "' must have ACTIVE status, got " + spec.status());
                }
                KeyEntry entry = new KeyEntry(alg, kid, spec.material(), spec.status(), isPrimary);
                resolvedByKid.put(kid, entry);
                if (isPrimary) {
                    KeyEntry prev = primaryByAlg.put(alg, entry);
                    if (prev != null) {
                        throw new PrimaryKeyAlreadyExistsException(alg, prev.kid());
                    }
                }
            }

            if (requirePrimaryPerAlg) {
                for (String alg : seenAlgorithms.keySet()) {
                    if (!primaryByAlg.containsKey(alg)) {
                        throw new IllegalStateException("Algorithm '" + alg + "' is missing primaryKid");
                    }
                }
            }

            return new InMemoryKeyRepository(
                    Map.copyOf(resolvedByKid),
                    Map.copyOf(primaryByAlg));
        }
    }
}

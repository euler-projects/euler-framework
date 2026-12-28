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
package org.eulerframework.security.jwk;

import com.nimbusds.jose.jwk.JWK;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable, thread-safe in-memory {@link JwkRepository} enforcing globally
 * unique {@code kid}s across all algorithms and key types.
 */
public final class InMemoryJwkRepository implements JwkRepository {

    private final Map<String, JwkEntry> byKid;
    private final List<JwkEntry> allEntries;
    private final String cachedFingerprint;

    public InMemoryJwkRepository(@Nullable Collection<JwkEntry> initialEntries) {
        Builder builder = builder();
        if (!CollectionUtils.isEmpty(initialEntries)) {
            for (JwkEntry entry : initialEntries) {
                builder.addJwk(entry);
            }
        }
        InMemoryJwkRepository built = builder.build();
        this.byKid = built.byKid;
        this.allEntries = built.allEntries;
        this.cachedFingerprint = built.cachedFingerprint;
    }

    private InMemoryJwkRepository(Map<String, JwkEntry> byKid) {
        this.byKid = byKid;
        this.allEntries = List.copyOf(byKid.values());
        this.cachedFingerprint = JwkEntry.hashFingerprints(this.allEntries);
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public JwkEntry getJwk(String kid) {
        Assert.hasText(kid, "kid must not be blank");
        JwkEntry entry = this.byKid.get(kid);
        if (entry == null) {
            throw new IllegalStateException("No key registered with kid '" + kid + "'");
        }
        if (!entry.canDecrypt()) {
            throw new IllegalStateException("Key '" + kid + "' (algorithm '"
                    + entry.alg() + "') is " + entry.status());
        }
        return entry;
    }

    @Override
    public @Nullable JWK getPublicJwk(String kid) {
        Assert.hasText(kid, "kid must not be blank");
        JwkEntry entry = this.byKid.get(kid);
        if (entry == null || entry.isExpired()) {
            return null;
        }
        return entry.jwk().toPublicJWK();
    }

    @Override
    public List<JWK> loadPublicJwks() {
        return this.allEntries.stream()
                .filter(entry -> entry.status() != JwkStatus.RETIRED)
                .map(entry -> entry.jwk().toPublicJWK())
                .filter(Objects::nonNull)
                .toList();
    }

    @Override
    public @Nullable JwkMetadata getMetadata(String kid) {
        Assert.hasText(kid, "kid must not be blank");
        JwkEntry entry = this.byKid.get(kid);
        return entry != null ? DefaultJwkMetadata.from(entry) : null;
    }

    @Override
    public List<JwkMetadata> loadMetadata(@Nullable String alg) {
        String filter = StringUtils.hasText(alg) ? alg.trim() : null;
        return this.allEntries.stream()
                .filter(entry -> filter == null || entry.alg().equalsIgnoreCase(filter))
                .<JwkMetadata>map(DefaultJwkMetadata::from)
                .toList();
    }

    @Override
    public List<JwkEntry> loadByStatus(JwkStatus status) {
        Assert.notNull(status, "status must not be null");
        return this.allEntries.stream()
                .filter(entry -> entry.status() == status)
                .toList();
    }

    @Override
    public List<JwkEntry> loadAll() {
        return this.allEntries;
    }

    @Override
    public String fingerprint() {
        return this.cachedFingerprint;
    }

    /** Builder for {@link InMemoryJwkRepository}. */
    public static final class Builder {

        private final Map<String, JwkEntry> byKid = new LinkedHashMap<>();

        private Builder() {
        }

        /** Registers a pre-built {@link JwkEntry} preserving its {@code status}. */
        public Builder addJwk(JwkEntry entry) {
            Objects.requireNonNull(entry, "entry must not be null");
            JwkEntry existing = this.byKid.get(entry.kid());
            if (existing != null) {
                throw new KeyAlreadyExistsException(entry.kid(), existing.alg());
            }
            this.byKid.put(entry.kid(), entry);
            return this;
        }

        /** Registers an {@link JwkStatus#ACTIVE} symmetric key ({@code kty=oct}). */
        public Builder addKey(String alg, String kid, byte[] material) {
            return addKey(alg, kid, material, JwkStatus.ACTIVE);
        }

        /** Registers a symmetric key ({@code kty=oct}) with explicit {@link JwkStatus}. */
        public Builder addKey(String alg, String kid, byte[] material, JwkStatus status) {
            return addJwk(new JwkEntry(alg, kid, material, status));
        }

        public InMemoryJwkRepository build() {
            return new InMemoryJwkRepository(Map.copyOf(this.byKid));
        }
    }
}

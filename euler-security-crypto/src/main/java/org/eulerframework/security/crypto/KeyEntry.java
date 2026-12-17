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

import org.springframework.util.Assert;

/**
 * Immutable snapshot of a single data-encryption key managed by the framework.
 *
 * <p>Used only by algorithms that require keyed cryptography (e.g.
 * {@code AES-256-GCM}). Algorithms without keys (such as {@code noop}) do not
 * go through {@link KeyRepository} or {@link KeyManageService}.
 *
 * <p>Persistence-layer audit fields (such as {@code createdDate} and
 * {@code modifiedDate}) are intentionally excluded from this domain record.
 *
 * @param alg      algorithm identifier this key belongs to, e.g.
 *                 {@code "AES-256-GCM"}; never blank
 * @param kid      globally unique key identifier across all algorithms; never blank
 * @param material raw key material the algorithm expects (e.g. 32 bytes for
 *                 AES-256); never {@code null}, never empty
 * @param status   availability status ({@link KeyStatus#ACTIVE} or
 *                 {@link KeyStatus#DISABLED}); never {@code null}
 * @param primary  {@code true} when this key is the designated write key for
 *                 {@code alg}; requires {@code status == KeyStatus.ACTIVE}
 */
public record KeyEntry(String alg, String kid, byte[] material, KeyStatus status, boolean primary) {

    /**
     * Convenience constructor for an {@link KeyStatus#ACTIVE} key with the
     * given {@code primary} flag.
     */
    public KeyEntry(String alg, String kid, byte[] material, boolean primary) {
        this(alg, kid, material, KeyStatus.ACTIVE, primary);
    }

    public KeyEntry {
        Assert.hasText(alg, "alg must not be blank");
        Assert.hasText(kid, "kid must not be blank");
        Assert.notNull(material, "material must not be null");
        if (material.length == 0) {
            throw new IllegalArgumentException("material must not be empty");
        }
        Assert.notNull(status, "status must not be null");
        if (primary && status != KeyStatus.ACTIVE) {
            throw new IllegalArgumentException("A primary key must have ACTIVE status, got " + status);
        }
    }

    @Override
    public String toString() {
        return "KeyEntry{alg=" + this.alg
                + ", kid=" + this.kid
                + ", status=" + this.status
                + ", primary=" + this.primary + '}';
    }
}

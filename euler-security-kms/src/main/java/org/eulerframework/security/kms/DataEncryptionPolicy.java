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
package org.eulerframework.security.kms;

import org.eulerframework.security.crypto.DataEncryptionSpec;
import org.jspecify.annotations.Nullable;

/**
 * Service-layer and web-facing DTO representation of the default
 * data-encryption policy managed by {@link DataEncryptionManageService}.
 *
 * <p>Nullable getters support partial-update ({@code PATCH}) semantics via
 * {@link DataEncryptionManageService#patchPolicy(DataEncryptionPolicy)}.
 */
public interface DataEncryptionPolicy {

    /**
     * Returns whether data encryption is enabled for new writes, or
     * {@code null} when unspecified in a {@code PATCH} payload.
     */
    @Nullable Boolean getEnabled();

    /**
     * Returns the canonical JWA content encryption algorithm identifier when
     * enabled (for example {@code "A256GCM"}), or {@code null} when disabled
     * or unspecified.
     */
    @Nullable String getAlg();

    /**
     * Returns the globally unique key identifier ({@code kid}) in
     * {@link org.eulerframework.security.jwk.JwkRepository} used for new writes
     * when enabled, or {@code null} when disabled or unspecified.
     */
    @Nullable String getKid();

    /**
     * Hydrates this DTO from an immutable {@link DataEncryptionSpec} snapshot.
     */
    void reloadSpec(DataEncryptionSpec spec);
}

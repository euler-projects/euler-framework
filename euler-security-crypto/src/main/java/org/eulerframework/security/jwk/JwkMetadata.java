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

import org.jspecify.annotations.Nullable;

import java.time.Instant;

/**
 * Non-secret metadata descriptor for an RFC 7517 JWK, deliberately separated
 * from the internal runtime {@link JwkEntry} snapshot so private or symmetric
 * secret key material never crosses metadata, management, or HTTP boundaries.
 *
 * <p>Following the same design philosophy as {@code EulerOAuth2Client} and
 * {@code AppAttestApp}, nullable getters
 * also support partial-update ({@code PATCH}) payloads via
 * {@link JwkManageService#patchJwk(JwkMetadata)}: fields left {@code null}
 * denote "unspecified; preserve the persisted value".
 */
public interface JwkMetadata {

    /**
     * Globally unique key identifier ({@code kid}) within the owning store, or
     * {@code null} when unspecified.
     */
    @Nullable String getKid();

    /**
     * RFC 7517 key type ({@code kty}, e.g. {@code "oct"}, {@code "RSA"},
     * {@code "EC"}), or {@code null} when unspecified.
     */
    @Nullable String getKty();

    /**
     * JWA algorithm identifier ({@code alg}, e.g. {@code "A256GCM"},
     * {@code "RS256"}, {@code "ES256"}), or {@code null} when unspecified.
     */
    @Nullable String getAlg();

    /**
     * RFC 7517 intended key use ({@code use}, e.g. {@code "enc"},
     * {@code "sig"}), or {@code null} when unspecified.
     */
    @Nullable String getUse();

    /**
     * Issued-at timestamp ({@code iat}), or {@code null} when unspecified.
     */
    @Nullable Instant getIat();

    /**
     * Whether the persisted JWK carries private or symmetric secret key
     * material, or {@code null} when unspecified.
     */
    @Nullable Boolean getHasPrivate();

    /**
     * Lifecycle availability status, or {@code null} when unspecified.
     */
    @Nullable JwkStatus getStatus();

    /**
     * Unpadded Base64URL-encoded SHA-256 fingerprint of this JWK entry, or
     * {@code null} when unspecified.
     */
    @Nullable String getFingerprint();

    /**
     * Hydrates this descriptor's non-secret metadata from an immutable
     * {@link JwkEntry} snapshot, deliberately omitting private/secret key
     * material.
     */
    void reloadJwkEntry(JwkEntry jwkEntry);
}

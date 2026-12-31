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
import org.springframework.util.Assert;

import java.time.Instant;
import java.util.Objects;

/**
 * Default pure-POJO implementation of {@link JwkMetadata}, safe for JSON
 * serialization and web-layer interaction because it carries only non-secret
 * JWK metadata.
 */
public class DefaultJwkMetadata implements JwkMetadata {

    private @Nullable String kid;
    private @Nullable String kty;
    private @Nullable String alg;
    private @Nullable String use;
    private @Nullable Instant iat;
    private @Nullable Boolean hasPrivate;
    private @Nullable JwkStatus status;
    private @Nullable String fingerprint;

    public DefaultJwkMetadata() {
    }

    public DefaultJwkMetadata(@Nullable String alg,
                              @Nullable String kid,
                              @Nullable JwkStatus status) {
        this.alg = alg;
        this.kid = kid;
        this.status = status;
    }

    public DefaultJwkMetadata(@Nullable String kid,
                              @Nullable String kty,
                              @Nullable String alg,
                              @Nullable String use,
                              @Nullable Instant iat,
                              @Nullable Boolean hasPrivate,
                              @Nullable JwkStatus status) {
        this(kid, kty, alg, use, iat, hasPrivate, status, null);
    }

    public DefaultJwkMetadata(@Nullable String kid,
                              @Nullable String kty,
                              @Nullable String alg,
                              @Nullable String use,
                              @Nullable Instant iat,
                              @Nullable Boolean hasPrivate,
                              @Nullable JwkStatus status,
                              @Nullable String fingerprint) {
        this.kid = kid;
        this.kty = kty;
        this.alg = alg;
        this.use = use;
        this.iat = iat;
        this.hasPrivate = hasPrivate;
        this.status = status;
        this.fingerprint = fingerprint;
    }

    public static DefaultJwkMetadata from(JwkEntry entry) {
        Assert.notNull(entry, "entry must not be null");
        DefaultJwkMetadata metadata = new DefaultJwkMetadata();
        metadata.reloadJwkEntry(entry);
        return metadata;
    }

    @Override
    public @Nullable String getKid() {
        return this.kid;
    }

    public void setKid(@Nullable String kid) {
        this.kid = kid;
    }

    @Override
    public @Nullable String getKty() {
        return this.kty;
    }

    public void setKty(@Nullable String kty) {
        this.kty = kty;
    }

    @Override
    public @Nullable String getAlg() {
        return this.alg;
    }

    public void setAlg(@Nullable String alg) {
        this.alg = alg;
    }

    @Override
    public @Nullable String getUse() {
        return this.use;
    }

    public void setUse(@Nullable String use) {
        this.use = use;
    }

    @Override
    public @Nullable Instant getIat() {
        return this.iat;
    }

    public void setIat(@Nullable Instant iat) {
        this.iat = iat;
    }

    @Override
    public @Nullable Boolean getHasPrivate() {
        return this.hasPrivate;
    }

    public void setHasPrivate(@Nullable Boolean hasPrivate) {
        this.hasPrivate = hasPrivate;
    }

    @Override
    public @Nullable JwkStatus getStatus() {
        return this.status;
    }

    public void setStatus(@Nullable JwkStatus status) {
        this.status = status;
    }

    @Override
    public @Nullable String getFingerprint() {
        return this.fingerprint;
    }

    public void setFingerprint(@Nullable String fingerprint) {
        this.fingerprint = fingerprint;
    }

    @Override
    public void reloadJwkEntry(JwkEntry jwkEntry) {
        Assert.notNull(jwkEntry, "jwkEntry must not be null");
        this.kid = jwkEntry.kid();
        this.kty = jwkEntry.kty();
        this.alg = jwkEntry.alg();
        this.use = jwkEntry.keyUse();
        this.iat = jwkEntry.iat();
        this.hasPrivate = jwkEntry.hasPrivateKey();
        this.status = jwkEntry.status();
        this.fingerprint = JwkUtils.encodeFingerprint(jwkEntry.fingerprint());
    }

    @Override
    public boolean equals(@Nullable Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DefaultJwkMetadata that)) {
            return false;
        }
        return Objects.equals(this.kid, that.kid)
                && Objects.equals(this.kty, that.kty)
                && Objects.equals(this.alg, that.alg)
                && Objects.equals(this.use, that.use)
                && Objects.equals(this.iat, that.iat)
                && Objects.equals(this.hasPrivate, that.hasPrivate)
                && this.status == that.status
                && Objects.equals(this.fingerprint, that.fingerprint);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                this.kid, this.kty, this.alg, this.use, this.iat, this.hasPrivate, this.status, this.fingerprint);
    }

    @Override
    public String toString() {
        return "DefaultJwkMetadata{kid=" + this.kid
                + ", kty=" + this.kty
                + ", alg=" + this.alg
                + ", use=" + this.use
                + ", status=" + this.status
                + ", hasPrivate=" + this.hasPrivate
                + ", fingerprint=" + this.fingerprint + '}';
    }
}

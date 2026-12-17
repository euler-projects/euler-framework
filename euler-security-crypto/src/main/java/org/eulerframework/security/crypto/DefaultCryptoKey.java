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

import java.util.Objects;

/**
 * Default mutable pure-POJO implementation of {@link CryptoKey} used for
 * service-layer interaction and JSON serialization/deserialization in the web
 * layer.
 */
public class DefaultCryptoKey implements CryptoKey {

    private @Nullable String kid;
    private @Nullable String alg;
    private @Nullable KeyStatus status;
    private @Nullable Boolean primary;

    public DefaultCryptoKey() {
    }

    public DefaultCryptoKey(@Nullable String alg,
                            @Nullable String kid,
                            @Nullable KeyStatus status,
                            @Nullable Boolean primary) {
        this.alg = alg;
        this.kid = kid;
        this.status = status;
        this.primary = primary;
    }

    @Override
    public @Nullable String getKid() {
        return this.kid;
    }

    public void setKid(@Nullable String kid) {
        this.kid = kid;
    }

    @Override
    public @Nullable String getAlg() {
        return this.alg;
    }

    public void setAlg(@Nullable String alg) {
        this.alg = alg;
    }

    @Override
    public @Nullable KeyStatus getStatus() {
        return this.status;
    }

    public void setStatus(@Nullable KeyStatus status) {
        this.status = status;
    }

    @Override
    public @Nullable Boolean getPrimary() {
        return this.primary;
    }

    public void setPrimary(@Nullable Boolean primary) {
        this.primary = primary;
    }

    @Override
    public void reloadKeyEntry(KeyEntry keyEntry) {
        Assert.notNull(keyEntry, "keyEntry must not be null");
        this.kid = keyEntry.kid();
        this.alg = keyEntry.alg();
        this.status = keyEntry.status();
        this.primary = keyEntry.primary();
    }

    @Override
    public boolean equals(@Nullable Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DefaultCryptoKey that)) {
            return false;
        }
        return Objects.equals(this.kid, that.kid)
                && Objects.equals(this.alg, that.alg)
                && this.status == that.status
                && Objects.equals(this.primary, that.primary);
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.kid, this.alg, this.status, this.primary);
    }

    @Override
    public String toString() {
        return "DefaultCryptoKey{kid='" + this.kid
                + "', alg='" + this.alg
                + "', status=" + this.status
                + ", primary=" + this.primary
                + '}';
    }
}

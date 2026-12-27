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
import org.springframework.util.Assert;

import java.util.Objects;

/**
 * Default mutable pure-POJO implementation of {@link DataEncryptionPolicy} used
 * for service-layer interaction and JSON serialization/deserialization in the
 * web layer.
 */
public class DefaultDataEncryptionPolicy implements DataEncryptionPolicy {

    private @Nullable Boolean enabled;
    private @Nullable String alg;
    private @Nullable String kid;

    public DefaultDataEncryptionPolicy() {
    }

    public DefaultDataEncryptionPolicy(@Nullable Boolean enabled,
                                       @Nullable String alg,
                                       @Nullable String kid) {
        this.enabled = enabled;
        this.alg = alg;
        this.kid = kid;
    }

    public static DefaultDataEncryptionPolicy fromSpec(DataEncryptionSpec spec) {
        DefaultDataEncryptionPolicy dto = new DefaultDataEncryptionPolicy();
        dto.reloadSpec(spec);
        return dto;
    }

    @Override
    public @Nullable Boolean getEnabled() {
        return this.enabled;
    }

    public void setEnabled(@Nullable Boolean enabled) {
        this.enabled = enabled;
    }

    @Override
    public @Nullable String getAlg() {
        return this.alg;
    }

    public void setAlg(@Nullable String alg) {
        this.alg = alg;
    }

    @Override
    public @Nullable String getKid() {
        return this.kid;
    }

    public void setKid(@Nullable String kid) {
        this.kid = kid;
    }

    @Override
    public void reloadSpec(DataEncryptionSpec spec) {
        Assert.notNull(spec, "spec must not be null");
        this.enabled = spec.enabled();
        this.alg = spec.alg();
        this.kid = spec.kid();
    }

    @Override
    public boolean equals(@Nullable Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof DefaultDataEncryptionPolicy that)) {
            return false;
        }
        return Objects.equals(this.enabled, that.enabled)
                && Objects.equals(this.alg, that.alg)
                && Objects.equals(this.kid, that.kid);
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.enabled, this.alg, this.kid);
    }

    @Override
    public String toString() {
        return "DefaultDataEncryptionPolicy{enabled=" + this.enabled
                + ", alg='" + this.alg
                + "', kid='" + this.kid
                + "'}";
    }
}

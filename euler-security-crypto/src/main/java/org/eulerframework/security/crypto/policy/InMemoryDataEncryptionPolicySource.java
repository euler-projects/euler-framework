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
package org.eulerframework.security.crypto.policy;

import org.jspecify.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe in-memory {@link DataEncryptionPolicySource} requiring no
 * external storage or {@code euler-setting} dependency.
 */
public class InMemoryDataEncryptionPolicySource implements DataEncryptionPolicySource {

    private final AtomicReference<@Nullable DataEncryptionPolicy> policyRef;

    public InMemoryDataEncryptionPolicySource() {
        this.policyRef = new AtomicReference<>();
    }

    public InMemoryDataEncryptionPolicySource(DataEncryptionPolicy initialPolicy) {
        this.policyRef = new AtomicReference<>(
                Objects.requireNonNull(initialPolicy, "initialPolicy must not be null"));
    }

    @Override
    public DataEncryptionPolicy getPolicy() {
        DataEncryptionPolicy current = this.policyRef.get();
        return current != null ? current : DataEncryptionPolicy.DISABLED;
    }

    @Override
    public DataEncryptionPolicy loadPolicy() {
        return getPolicy();
    }

    @Override
    public DataEncryptionPolicy savePolicy(DataEncryptionPolicy policy) {
        Objects.requireNonNull(policy, "policy must not be null");
        this.policyRef.set(policy);
        return policy;
    }

    @Override
    public boolean initializeIfAbsent(DataEncryptionPolicy initialPolicy) {
        Objects.requireNonNull(initialPolicy, "initialPolicy must not be null");
        return this.policyRef.compareAndSet(null, initialPolicy);
    }
}

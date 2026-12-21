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
import org.springframework.util.Assert;

/**
 * Default pure-POJO implementation of {@link ManagedJwk}, decoupled from any
 * persistence framework.
 */
public class DefaultManagedJwk implements ManagedJwk {

    private String kid;
    private JWK jwk;
    private JwkStatus status;

    public DefaultManagedJwk() {
    }

    public DefaultManagedJwk(String kid, JWK jwk, JwkStatus status) {
        this.kid = kid;
        this.jwk = jwk;
        this.status = status;
    }

    public static DefaultManagedJwk from(JwkEntry entry) {
        Assert.notNull(entry, "entry must not be null");
        DefaultManagedJwk managedJwk = new DefaultManagedJwk();
        managedJwk.reloadJwkEntry(entry);
        return managedJwk;
    }

    @Override
    public String getKid() {
        return this.kid;
    }

    public void setKid(String kid) {
        this.kid = kid;
    }

    @Override
    public JWK getJwk() {
        return this.jwk;
    }

    public void setJwk(JWK jwk) {
        this.jwk = jwk;
    }

    @Override
    public JwkStatus getStatus() {
        return this.status;
    }

    public void setStatus(JwkStatus status) {
        this.status = status;
    }

    @Override
    public void reloadJwkEntry(JwkEntry jwkEntry) {
        Assert.notNull(jwkEntry, "jwkEntry must not be null");
        this.kid = jwkEntry.kid();
        this.jwk = jwkEntry.jwk();
        this.status = jwkEntry.status();
    }

    @Override
    public String toString() {
        return "DefaultManagedJwk{kid=" + this.kid
                + ", status=" + this.status
                + ", hasPrivate=" + (this.jwk != null && this.jwk.isPrivate()) + '}';
    }
}

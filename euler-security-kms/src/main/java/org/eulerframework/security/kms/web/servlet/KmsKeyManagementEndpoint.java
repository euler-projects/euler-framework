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
package org.eulerframework.security.kms.web.servlet;

import jakarta.servlet.ServletException;
import org.eulerframework.security.crypto.encrypt.JweDataEncryptor;
import org.eulerframework.security.crypto.keygen.DefaultKeyMaterialGenerator;
import org.eulerframework.security.crypto.keygen.KeyMaterialGenerator;
import org.eulerframework.security.jwk.DefaultJwkMetadata;
import org.eulerframework.security.jwk.IllegalKeyStateTransitionException;
import org.eulerframework.security.jwk.JwkEntry;
import org.eulerframework.security.jwk.JwkManageService;
import org.eulerframework.security.jwk.JwkMetadata;
import org.eulerframework.security.jwk.JwkStatus;
import org.eulerframework.security.jwk.KeyAlreadyExistsException;
import org.eulerframework.security.jwk.KeyNotFoundException;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Functional Spring WebMVC administrative endpoint for managing persistent
 * cryptographic keys via {@link JwkManageService}.
 *
 * <p>Decoupled from Spring Boot configuration property names: callers (such as
 * {@code euler-boot-autoconfigure}) pass the mount {@code basePath} directly
 * to {@link #routerFunction(String)}, allowing multiple keystores to be mounted
 * at distinct paths if needed.
 *
 * <h2>Routes (relative to {@code basePath})</h2>
 * <ul>
 *   <li>{@code GET <basePath>} ({@code ?alg=}) &mdash; list managed keys as {@link JwkMetadata}</li>
 *   <li>{@code GET <basePath>/{kid}} &mdash; fetch a single key by globally unique {@code kid}</li>
 *   <li>{@code POST <basePath>} &mdash; generate and persist a new {@code ACTIVE} symmetric key</li>
 *   <li>{@code PUT <basePath>/{kid}} &mdash; full-overwrite mutable key state ({@code status})</li>
 *   <li>{@code PATCH <basePath>/{kid}} &mdash; partially update mutable key state ({@code status})</li>
 *   <li>{@code DELETE <basePath>/{kid}} &mdash; permanently delete a key</li>
 * </ul>
 */
public class KmsKeyManagementEndpoint {

    private final JwkManageService jwkManageService;
    private final KeyMaterialGenerator keyMaterialGenerator;

    public KmsKeyManagementEndpoint(JwkManageService jwkManageService) {
        this(jwkManageService, new DefaultKeyMaterialGenerator());
    }

    public KmsKeyManagementEndpoint(JwkManageService jwkManageService,
                                    KeyMaterialGenerator keyMaterialGenerator) {
        this.jwkManageService = Objects.requireNonNull(jwkManageService, "jwkManageService must not be null");
        this.keyMaterialGenerator = Objects.requireNonNull(
                keyMaterialGenerator, "keyMaterialGenerator must not be null");
    }

    public RouterFunction<ServerResponse> routerFunction(String basePath) {
        String normalized = normalizeBasePath(basePath);
        String prefix = "/".equals(normalized) ? "" : normalized;
        return RouterFunctions.route()
                .GET(normalized, this::listKeys)
                .GET(prefix + "/{kid}", this::getKey)
                .POST(normalized, this::generateKey)
                .PUT(prefix + "/{kid}", this::updateKey)
                .PATCH(prefix + "/{kid}", this::patchKey)
                .DELETE(prefix + "/{kid}", this::deleteKey)
                .build();
    }

    private ServerResponse listKeys(ServerRequest request) {
        String alg = request.param("alg").orElse(null);
        try {
            List<JwkMetadata> keys = this.jwkManageService.listJwks(alg);
            return ServerResponse.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(keys);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    private ServerResponse getKey(ServerRequest request) {
        String kid = request.pathVariable("kid");
        JwkMetadata key;
        try {
            key = this.jwkManageService.loadJwkByKid(kid);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
        if (key == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Key not found with kid '" + kid + "'");
        }
        return ServerResponse.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(key);
    }

    private ServerResponse generateKey(ServerRequest request) {
        DefaultJwkMetadata payload = readOptionalBody(request, DefaultJwkMetadata.class);
        if (payload != null && payload.getStatus() != null && payload.getStatus() != JwkStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Newly generated keys must have ACTIVE status");
        }
        String alg = (payload != null && StringUtils.hasText(payload.getAlg()))
                ? Objects.requireNonNull(payload.getAlg())
                : JweDataEncryptor.DEFAULT_ALGORITHM;
        String requestedKid = payload != null ? payload.getKid() : null;
        String resolvedKid = StringUtils.hasText(requestedKid)
                ? Objects.requireNonNull(requestedKid)
                : UUID.randomUUID().toString();
        try {
            String canonicalAlg = alg.toUpperCase(Locale.ROOT);
            byte[] material = this.keyMaterialGenerator.generateKeyMaterial(canonicalAlg);
            JwkMetadata created = this.jwkManageService.createJwk(
                    new JwkEntry(canonicalAlg, resolvedKid, material, JwkStatus.ACTIVE));
            return ServerResponse.status(HttpStatus.CREATED)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(created);
        }
        catch (KeyAlreadyExistsException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    private ServerResponse updateKey(ServerRequest request) {
        String kid = request.pathVariable("kid");
        DefaultJwkMetadata payload = readBody(request, DefaultJwkMetadata.class);
        payload.setKid(kid);
        try {
            this.jwkManageService.updateJwk(payload);
            JwkMetadata updated = this.jwkManageService.loadJwkByKid(kid);
            if (updated == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Key not found with kid '" + kid + "'");
            }
            return ServerResponse.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(updated);
        }
        catch (KeyNotFoundException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ex.getMessage(), ex);
        }
        catch (IllegalKeyStateTransitionException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    private ServerResponse patchKey(ServerRequest request) {
        String kid = request.pathVariable("kid");
        DefaultJwkMetadata payload = readBody(request, DefaultJwkMetadata.class);
        payload.setKid(kid);
        try {
            this.jwkManageService.patchJwk(payload);
            JwkMetadata updated = this.jwkManageService.loadJwkByKid(kid);
            if (updated == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Key not found with kid '" + kid + "'");
            }
            return ServerResponse.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(updated);
        }
        catch (KeyNotFoundException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ex.getMessage(), ex);
        }
        catch (IllegalKeyStateTransitionException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    private ServerResponse deleteKey(ServerRequest request) {
        String kid = request.pathVariable("kid");
        try {
            this.jwkManageService.deleteJwk(kid);
            return ServerResponse.noContent().build();
        }
        catch (KeyNotFoundException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ex.getMessage(), ex);
        }
        catch (IllegalKeyStateTransitionException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    private static <T> @Nullable T readOptionalBody(ServerRequest request, Class<T> bodyType) {
        if (request.headers().contentLength().orElse(-1L) == 0L
                || request.headers().contentType().isEmpty()) {
            return null;
        }
        return readBody(request, bodyType);
    }

    private static <T> T readBody(ServerRequest request, Class<T> bodyType) {
        try {
            return request.body(bodyType);
        }
        catch (HttpMessageNotReadableException | ServletException | IOException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid request body", ex);
        }
    }

    private static String normalizeBasePath(String basePath) {
        Assert.hasText(basePath, "basePath must not be blank");
        String path = basePath.trim();
        if (path.length() > 1 && path.endsWith("/")) {
            throw new IllegalArgumentException("basePath must not end with '/': '" + basePath + "'");
        }
        return path.startsWith("/") ? path : "/" + path;
    }
}

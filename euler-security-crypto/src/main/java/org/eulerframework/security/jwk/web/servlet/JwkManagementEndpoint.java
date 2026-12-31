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
package org.eulerframework.security.jwk.web.servlet;

import jakarta.servlet.ServletException;
import org.eulerframework.security.jwk.DefaultJwkMetadata;
import org.eulerframework.security.jwk.IllegalKeyStateTransitionException;
import org.eulerframework.security.jwk.JwkManageService;
import org.eulerframework.security.jwk.JwkMetadata;
import org.eulerframework.security.jwk.KeyAlreadyExistsException;
import org.eulerframework.security.jwk.KeyNotFoundException;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.Assert;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

/**
 * Functional Spring WebMVC administrative endpoint for managing persistent
 * RFC 7517 JWKs via a {@link JwkManageService}.
 *
 * <p>Designed to be instantiated multiple times—each instance binds to its own
 * {@link JwkManageService} (for example a data-encryption DEK keystore or an
 * OAuth2 signing keystore) and mounts under a caller-supplied {@code basePath}
 * via {@link #routerFunction(String)}. Key material generation is delegated
 * entirely to {@link JwkManageService#generateJwk(JwkMetadata)}.
 *
 * <h2>Routes (relative to {@code basePath})</h2>
 * <ul>
 *   <li>{@code GET <basePath>} ({@code ?alg=}) &mdash; list managed keys as {@link JwkMetadata}</li>
 *   <li>{@code GET <basePath>/{kid}} &mdash; fetch a single key by globally unique {@code kid}</li>
 *   <li>{@code POST <basePath>} &mdash; generate and persist a new key via {@link JwkManageService#generateJwk(JwkMetadata)}</li>
 *   <li>{@code PUT <basePath>/{kid}} &mdash; full-overwrite mutable key state ({@code status})</li>
 *   <li>{@code PATCH <basePath>/{kid}} &mdash; partially update mutable key state ({@code status})</li>
 *   <li>{@code DELETE <basePath>/{kid}} &mdash; permanently delete a key</li>
 * </ul>
 */
public class JwkManagementEndpoint {

    private final JwkManageService jwkManageService;

    public JwkManagementEndpoint(JwkManageService jwkManageService) {
        this.jwkManageService = Objects.requireNonNull(jwkManageService, "jwkManageService must not be null");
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
        JwkMetadata spec = payload != null ? payload : new DefaultJwkMetadata();
        try {
            JwkMetadata created = this.jwkManageService.generateJwk(spec);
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
        catch (UnsupportedOperationException ex) {
            throw new ResponseStatusException(HttpStatus.METHOD_NOT_ALLOWED, ex.getMessage(), ex);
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

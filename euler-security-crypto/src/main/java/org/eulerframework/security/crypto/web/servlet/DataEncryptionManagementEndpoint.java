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
package org.eulerframework.security.crypto.web.servlet;

import jakarta.servlet.ServletException;
import org.eulerframework.security.crypto.DataEncryptionManageService;
import org.eulerframework.security.crypto.DataEncryptionPolicy;
import org.eulerframework.security.crypto.DefaultDataEncryptionPolicy;
import org.eulerframework.security.jwk.IllegalKeyStateTransitionException;
import org.eulerframework.security.jwk.JwkMetadata;
import org.eulerframework.security.jwk.KeyNotFoundException;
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
 * Functional Spring WebMVC administrative endpoint for managing the persistent
 * default data-encryption policy via {@link DataEncryptionManageService}.
 *
 * <p>Decoupled from Spring Boot configuration property names: callers (such as
 * {@code euler-boot-autoconfigure}) pass the mount {@code basePath} directly
 * to {@link #routerFunction(String)}.
 *
 * <h2>Routes (relative to {@code basePath})</h2>
 * <ul>
 *   <li>{@code GET <basePath>} &mdash; fetch the current {@link DataEncryptionPolicy}</li>
 *   <li>{@code GET <basePath>/algorithms} &mdash; list supported JWA data-encryption algorithms</li>
 *   <li>{@code GET <basePath>/keys} ({@code ?alg=}) &mdash; list {@link JwkMetadata} candidates eligible for binding</li>
 *   <li>{@code PUT <basePath>} &mdash; full-overwrite the data-encryption policy</li>
 *   <li>{@code PATCH <basePath>} &mdash; partially update the data-encryption policy</li>
 * </ul>
 */
public class DataEncryptionManagementEndpoint {

    private final DataEncryptionManageService dataEncryptionManageService;

    public DataEncryptionManagementEndpoint(DataEncryptionManageService dataEncryptionManageService) {
        this.dataEncryptionManageService = Objects.requireNonNull(
                dataEncryptionManageService, "dataEncryptionManageService must not be null");
    }

    public RouterFunction<ServerResponse> routerFunction(String basePath) {
        String normalized = normalizeBasePath(basePath);
        String prefix = "/".equals(normalized) ? "" : normalized;
        return RouterFunctions.route()
                .GET(normalized, this::getPolicy)
                .GET(prefix + "/algorithms", this::listSupportedAlgorithms)
                .GET(prefix + "/keys", this::listAvailableKeys)
                .PUT(normalized, this::updatePolicy)
                .PATCH(normalized, this::patchPolicy)
                .build();
    }

    private ServerResponse getPolicy(ServerRequest request) {
        return ServerResponse.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(this.dataEncryptionManageService.loadPolicy());
    }

    private ServerResponse listSupportedAlgorithms(ServerRequest request) {
        return ServerResponse.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(this.dataEncryptionManageService.supportedAlgorithms());
    }

    private ServerResponse listAvailableKeys(ServerRequest request) {
        String alg = request.param("alg").orElse(null);
        try {
            List<JwkMetadata> keys = this.dataEncryptionManageService.listAvailableKeys(alg);
            return ServerResponse.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(keys);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    private ServerResponse updatePolicy(ServerRequest request) {
        DefaultDataEncryptionPolicy payload = readBody(request, DefaultDataEncryptionPolicy.class);
        try {
            DataEncryptionPolicy updated = this.dataEncryptionManageService.updatePolicy(payload);
            return ServerResponse.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(updated);
        }
        catch (KeyNotFoundException | IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
        catch (IllegalKeyStateTransitionException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
        }
    }

    private ServerResponse patchPolicy(ServerRequest request) {
        DefaultDataEncryptionPolicy payload = readBody(request, DefaultDataEncryptionPolicy.class);
        try {
            DataEncryptionPolicy patched = this.dataEncryptionManageService.patchPolicy(payload);
            return ServerResponse.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(patched);
        }
        catch (KeyNotFoundException | IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
        catch (IllegalKeyStateTransitionException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
        }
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

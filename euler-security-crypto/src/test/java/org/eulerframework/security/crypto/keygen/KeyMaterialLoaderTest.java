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
package org.eulerframework.security.crypto.keygen;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.ResourceLoader;
import org.springframework.security.crypto.keygen.KeyGenerators;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KeyMaterialLoaderTest {

    @Test
    void loadsPlainFilesystemPathAndFileUrlWithPosixPermissionCheck(@TempDir Path tempDir) throws Exception {
        byte[] expected = KeyGenerators.secureRandom(32).generateKey();
        Path keyFile = tempDir.resolve("master.key");
        Files.write(keyFile, expected);
        Files.setPosixFilePermissions(keyFile, PosixFilePermissions.fromString("rw-------"));

        byte[] fromPlainPath = KeyMaterialLoader.load(
                "A256GCM", "k1", keyFile.toAbsolutePath().toString(), null, new DefaultResourceLoader());
        assertThat(fromPlainPath).isEqualTo(expected);

        byte[] fromFileUrl = KeyMaterialLoader.load(
                "A256GCM", "k1", keyFile.toUri().toString(), null, new DefaultResourceLoader());
        assertThat(fromFileUrl).isEqualTo(expected);

        // Overly permissive file permissions are rejected for both plain path and file: URL
        Files.setPosixFilePermissions(keyFile, PosixFilePermissions.fromString("rw-r--r--"));
        assertThatThrownBy(() -> KeyMaterialLoader.load(
                "A256GCM", "k1", keyFile.toUri().toString(), null, new DefaultResourceLoader()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("0600");
    }

    @Test
    void loadsFromNonFileSpringResourceAndValidatesExactByteLength() {
        byte[] expected = KeyGenerators.secureRandom(32).generateKey();
        ResourceLoader validLoader = new DefaultResourceLoader() {
            @Override
            public org.springframework.core.io.Resource getResource(String location) {
                return new ByteArrayResource(expected);
            }
        };
        byte[] loaded = KeyMaterialLoader.load("A256GCM", "k1", "classpath:keys/dev.key", null, validLoader);
        assertThat(loaded).isEqualTo(expected);

        ResourceLoader wrongLengthLoader = new DefaultResourceLoader() {
            @Override
            public org.springframework.core.io.Resource getResource(String location) {
                return new ByteArrayResource(new byte[16]);
            }
        };
        assertThatThrownBy(() -> KeyMaterialLoader.load(
                "A256GCM", "k1", "classpath:keys/short.key", null, wrongLengthLoader))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("32 bytes");

        assertThat(KeyMaterialLoader.load("A128GCM", "k16", null, Map.of("passphrase", "dev"), null)).hasSize(16);
        assertThat(KeyMaterialLoader.load("A256CBC-HS512", "k64", null, Map.of("passphrase", "dev"), null)).hasSize(64);
    }
}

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

import com.nimbusds.jose.EncryptionMethod;
import org.eulerframework.security.crypto.encrypt.JweTextEncryptor;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.util.Assert;
import org.springframework.util.ResourceUtils;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Helper for loading raw symmetric key material from a Spring {@link Resource}
 * ({@code file:...}, {@code classpath:...}, or plain filesystem path) or a
 * development-only passphrase.
 */
public final class KeyMaterialLoader {

    private static final Logger log = LoggerFactory.getLogger(KeyMaterialLoader.class);

    private static final int DEFAULT_KEY_LENGTH_BYTES = 32;

    private static final Set<PosixFilePermission> ALLOWED_KEY_FILE_PERMS = EnumSet.of(
            PosixFilePermission.OWNER_READ,
            PosixFilePermission.OWNER_WRITE);

    private KeyMaterialLoader() {
    }

    /**
     * Load symmetric key material for {@code alg} using a {@code keyFile}
     * location resolved via {@code resourceLoader} (honouring {@code file:...},
     * {@code classpath:...}, and plain filesystem paths; takes precedence) or
     * {@code properties.passphrase} (development only).
     */
    public static byte[] load(String alg,
                              String kid,
                              @Nullable String keyFile,
                              @Nullable Map<String, String> properties,
                              @Nullable ResourceLoader resourceLoader) {
        Assert.hasText(alg, "alg must not be blank");
        Assert.hasText(kid, "kid must not be blank");
        int expectedBytes = resolveExpectedKeyLengthBytes(alg);

        if (StringUtils.hasText(keyFile)) {
            Resource resource = resolveResource(keyFile, resourceLoader);
            return loadFromKeyResource(resource, expectedBytes);
        }
        if (properties != null) {
            String passphrase = properties.get("passphrase");
            if (StringUtils.hasText(passphrase)) {
                return deriveFromPassphrase(passphrase.toCharArray(), expectedBytes);
            }
        }
        throw new IllegalStateException("No key material source configured for alg '"
                + alg + "', kid '" + kid + "' — provide 'key-file' or 'passphrase' "
                + "in the key's properties");
    }

    /**
     * Resolve a Spring {@link Resource} location ({@code file:...},
     * {@code classpath:...}, etc.) or a plain filesystem path.
     */
    private static Resource resolveResource(String location, @Nullable ResourceLoader resourceLoader) {
        Assert.hasText(location, "location must not be blank");
        if (ResourceUtils.isUrl(location)) {
            ResourceLoader loader = resourceLoader != null ? resourceLoader : new DefaultResourceLoader();
            return loader.getResource(location);
        }
        return new FileSystemResource(location);
    }

    /**
     * Read an {@code expectedLengthBytes}-byte binary key from a Spring
     * {@link Resource}, enforcing strict {@code <= 0600} POSIX permissions
     * whenever the resource resolves to a filesystem file.
     */
    private static byte[] loadFromKeyResource(Resource resource, int expectedLengthBytes) {
        Assert.notNull(resource, "resource must not be null");
        Assert.isTrue(expectedLengthBytes > 0, "expectedLengthBytes must be positive");
        if (!resource.exists()) {
            throw new IllegalStateException("KEY resource does not exist: " + resource.getDescription());
        }
        if (resource.isFile()) {
            try {
                validatePosixPermissions(resource.getFile().toPath());
            }
            catch (IOException ex) {
                throw new IllegalStateException("Unable to inspect KEY file: " + resource.getDescription(), ex);
            }
        }
        byte[] raw;
        try (InputStream in = resource.getInputStream()) {
            raw = in.readAllBytes();
        }
        catch (IOException ex) {
            throw new IllegalStateException("Unable to read KEY resource: " + resource.getDescription(), ex);
        }
        if (raw.length != expectedLengthBytes) {
            Arrays.fill(raw, (byte) 0);
            throw new IllegalStateException("KEY resource must be exactly " + expectedLengthBytes
                    + " bytes, got " + raw.length + " (" + resource.getDescription() + ")");
        }
        log.info("KEY material loaded from key resource: {}", resource.getDescription());
        return raw;
    }

    private static byte[] deriveFromPassphrase(char[] passphrase, int keyLengthBytes) {
        Assert.notNull(passphrase, "passphrase must not be null");
        if (passphrase.length == 0) {
            throw new IllegalStateException("passphrase must not be empty");
        }
        Assert.isTrue(keyLengthBytes > 0 && keyLengthBytes <= 64,
                "keyLengthBytes must be between 1 and 64");
        log.warn("KEY material is derived from a passphrase. "
                + "Passphrase mode is for development only and MUST NOT be used in production.");
        String digestAlg = keyLengthBytes <= 32 ? "SHA-256" : "SHA-512";
        try {
            MessageDigest md = MessageDigest.getInstance(digestAlg);
            byte[] full = md.digest(new String(passphrase).getBytes(StandardCharsets.UTF_8));
            return full.length == keyLengthBytes ? full : Arrays.copyOf(full, keyLengthBytes);
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(digestAlg + " unavailable", ex);
        }
    }

    private static int resolveExpectedKeyLengthBytes(String alg) {
        for (EncryptionMethod method : JweTextEncryptor.SUPPORTED_ENCRYPTION_METHODS) {
            if (method.getName().equalsIgnoreCase(alg)) {
                return method.cekBitLength() / 8;
            }
        }
        return DEFAULT_KEY_LENGTH_BYTES;
    }

    private static void validatePosixPermissions(Path keyFile) {
        PosixFileAttributeView view = Files.getFileAttributeView(keyFile, PosixFileAttributeView.class);
        if (view == null) {
            log.warn("Skipping POSIX permission check on non-POSIX filesystem for KEY file: {}", keyFile);
            return;
        }
        Set<PosixFilePermission> actual;
        try {
            actual = view.readAttributes().permissions();
        }
        catch (IOException ex) {
            throw new IllegalStateException("Unable to read POSIX permissions for KEY file: " + keyFile, ex);
        }
        for (PosixFilePermission perm : actual) {
            if (!ALLOWED_KEY_FILE_PERMS.contains(perm)) {
                throw new IllegalStateException("KEY file " + keyFile
                        + " has overly permissive permissions " + actual
                        + "; required \u2264 0600 (rw- --- ---)");
            }
        }
    }
}

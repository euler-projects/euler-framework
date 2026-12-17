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

import com.nimbusds.jose.EncryptionMethod;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.keygen.KeyGenerators;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Helper for turning filesystem- or passphrase-based key sources into raw key
 * material suitable for {@link KeyEntry#material()}.
 *
 * <h2>Sources</h2>
 * <ul>
 *   <li>{@link #loadFromKeyFile(Path, int)} — production-recommended. The file
 *       MUST contain the exact byte length required by the algorithm (32 bytes
 *       for {@code A256GCM}) and have POSIX permissions {@code 0600}.</li>
 *   <li>{@link #deriveFromPassphrase(char[], int)} — development only. Derives
 *       key bytes deterministically via SHA-256 (or SHA-512 for 48/64-byte
 *       CBC-HMAC keys).</li>
 * </ul>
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
     * Load key material for {@code alg} using a top-level {@code keyFile} path
     * (takes precedence) or {@code properties.passphrase} (development only).
     */
    public static byte[] load(String alg,
                              String kid,
                              @Nullable String keyFile,
                              @Nullable Map<String, String> properties) {
        Assert.hasText(alg, "alg must not be blank");
        Assert.hasText(kid, "kid must not be blank");
        int expectedBytes = resolveExpectedKeyLengthBytes(alg);

        if (StringUtils.hasText(keyFile)) {
            return loadFromKeyFile(Paths.get(keyFile), expectedBytes);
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
     * Read a 32-byte binary key from {@code keyFile} with strict {@code 0600}
     * POSIX permission check.
     */
    public static byte[] loadFromKeyFile(Path keyFile) {
        return loadFromKeyFile(keyFile, DEFAULT_KEY_LENGTH_BYTES);
    }

    /**
     * Read an {@code expectedLengthBytes}-byte binary key from {@code keyFile}
     * with strict {@code 0600} POSIX permission check.
     */
    public static byte[] loadFromKeyFile(Path keyFile, int expectedLengthBytes) {
        Assert.notNull(keyFile, "keyFile must not be null");
        Assert.isTrue(expectedLengthBytes > 0, "expectedLengthBytes must be positive");
        if (!Files.exists(keyFile)) {
            throw new IllegalStateException("KEY file does not exist: " + keyFile);
        }
        validatePosixPermissions(keyFile);
        byte[] raw;
        try {
            raw = Files.readAllBytes(keyFile);
        }
        catch (IOException ex) {
            throw new IllegalStateException("Unable to read KEY file: " + keyFile, ex);
        }
        if (raw.length != expectedLengthBytes) {
            Arrays.fill(raw, (byte) 0);
            throw new IllegalStateException("KEY file must be exactly " + expectedLengthBytes
                    + " bytes, got " + raw.length + " (" + keyFile + ")");
        }
        log.info("KEY material loaded from key file: {}", keyFile);
        return raw;
    }

    /**
     * Derive 32 bytes from a passphrase via SHA-256. Development only.
     */
    public static byte[] deriveFromPassphrase(char[] passphrase) {
        return deriveFromPassphrase(passphrase, DEFAULT_KEY_LENGTH_BYTES);
    }

    /**
     * Derive {@code keyLengthBytes} (up to 64 bytes) from a passphrase via
     * SHA-256 (for {@code <= 32} bytes) or SHA-512 (for {@code 33..64} bytes).
     * Development only; emits a {@code WARN} on every call.
     */
    public static byte[] deriveFromPassphrase(char[] passphrase, int keyLengthBytes) {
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

    /**
     * Generate cryptographically random 32-byte (256-bit) key material.
     */
    public static byte[] generateKey() {
        return generateKey(DEFAULT_KEY_LENGTH_BYTES);
    }

    /**
     * Generate cryptographically random key material of {@code keyLengthBytes}
     * bytes via Spring Security Crypto's {@link KeyGenerators#secureRandom(int)}.
     */
    public static byte[] generateKey(int keyLengthBytes) {
        Assert.isTrue(keyLengthBytes > 0, "keyLengthBytes must be positive");
        return KeyGenerators.secureRandom(keyLengthBytes).generateKey();
    }

    static int resolveExpectedKeyLengthBytes(String alg) {
        for (EncryptionMethod method : JweDataCipher.SUPPORTED_ENCRYPTION_METHODS) {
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

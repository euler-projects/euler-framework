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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Pure {@code spring-jdbc} ({@link JdbcOperations}) implementation of
 * {@link KeyManageService} storing KEK-wrapped cryptographic keys in a
 * relational database table (default {@link #DEFAULT_TABLE_NAME} /
 * {@code crypto_key}), modelled after Spring Authorization Server's
 * {@code JdbcOAuth2AuthorizationService}.
 *
 * <p>Decoupled from downstream encryption policies and free of
 * {@code TransactionOperations}, so {@code JdbcKeyManageService} depends only
 * on {@link JdbcOperations} ({@code DataSource}) and never participates in JPA
 * {@code EntityManagerFactory} / {@code JpaTransactionManager} initialization
 * cycles.
 *
 * <pre>{@code
 * CREATE TABLE crypto_key (
 *     kid              VARCHAR(128) NOT NULL,
 *     alg              VARCHAR(64)  NOT NULL,
 *     status           VARCHAR(32)  NOT NULL,
 *     wrapped_material TEXT         NOT NULL,
 *     created_date     DATETIME(3)  NOT NULL,
 *     modified_date    DATETIME(3)  NOT NULL,
 *     PRIMARY KEY (kid),
 *     KEY idx_crypto_key_alg (alg)
 * );
 * }</pre>
 */
public class JdbcKeyManageService implements KeyManageService {

    public static final String DEFAULT_TABLE_NAME = "crypto_key";
    public static final int MAX_ALG_LENGTH = 64;
    public static final int MAX_KID_LENGTH = 128;

    private static final Logger log = LoggerFactory.getLogger(JdbcKeyManageService.class);
    private static final Pattern SAFE_TABLE_NAME = Pattern.compile(
            "[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");

    // @formatter:off
    private static final String COLUMN_KID              = "kid";
    private static final String COLUMN_ALG              = "alg";
    private static final String COLUMN_STATUS           = "status";
    private static final String COLUMN_WRAPPED_MATERIAL = "wrapped_material";
    private static final String COLUMN_CREATED_DATE     = "created_date";
    private static final String COLUMN_MODIFIED_DATE    = "modified_date";
    // @formatter:on

    private record PersistedRow(String kid, String alg, KeyStatus status, String wrappedMaterial) {
    }

    private record StateRow(String kid, String alg, KeyStatus status) {
    }

    private static final RowMapper<PersistedRow> FULL_ROW_MAPPER = (rs, rowNum) -> new PersistedRow(
            rs.getString(COLUMN_KID),
            rs.getString(COLUMN_ALG),
            KeyStatus.valueOf(rs.getString(COLUMN_STATUS)),
            rs.getString(COLUMN_WRAPPED_MATERIAL));

    private static final RowMapper<StateRow> STATE_ROW_MAPPER = (rs, rowNum) -> new StateRow(
            rs.getString(COLUMN_KID),
            rs.getString(COLUMN_ALG),
            KeyStatus.valueOf(rs.getString(COLUMN_STATUS)));

    private final JdbcOperations jdbcOperations;
    private final KeyProtector keyProtector;
    private final KeyMaterialGenerator keyMaterialGenerator;

    private final String selectAllStateSql;
    private final String selectStateByAlgSql;
    private final String selectStateByKidSql;
    private final String selectAllFullSql;
    private final String selectByKidSql;
    private final String insertSql;
    private final String updateStateByKidSql;
    private final String updateWrappedMaterialCasSql;
    private final String deleteByKidSql;

    public JdbcKeyManageService(JdbcOperations jdbcOperations,
                                KeyProtector keyProtector) {
        this(jdbcOperations, keyProtector,
                new DefaultKeyMaterialGenerator(), DEFAULT_TABLE_NAME);
    }

    public JdbcKeyManageService(JdbcOperations jdbcOperations,
                                KeyProtector keyProtector,
                                KeyMaterialGenerator keyMaterialGenerator,
                                String tableName) {
        this.jdbcOperations = Objects.requireNonNull(jdbcOperations, "jdbcOperations must not be null");
        this.keyProtector = Objects.requireNonNull(keyProtector, "keyProtector must not be null");
        this.keyMaterialGenerator = Objects.requireNonNull(keyMaterialGenerator, "keyMaterialGenerator must not be null");
        Assert.hasText(tableName, "tableName must not be blank");
        if (!SAFE_TABLE_NAME.matcher(tableName).matches()) {
            throw new IllegalArgumentException("Invalid SQL table identifier: " + tableName);
        }

        String fullCols = String.join(", ",
                COLUMN_KID, COLUMN_ALG, COLUMN_STATUS, COLUMN_WRAPPED_MATERIAL);
        String stateCols = String.join(", ",
                COLUMN_KID, COLUMN_ALG, COLUMN_STATUS);

        this.selectAllStateSql = String.format(
                "SELECT %s FROM %s ORDER BY %s ASC, %s DESC, %s ASC",
                stateCols, tableName, COLUMN_ALG, COLUMN_CREATED_DATE, COLUMN_KID);
        this.selectStateByAlgSql = String.format(
                "SELECT %s FROM %s WHERE %s = ? ORDER BY %s DESC, %s ASC",
                stateCols, tableName, COLUMN_ALG, COLUMN_CREATED_DATE, COLUMN_KID);
        this.selectStateByKidSql = String.format(
                "SELECT %s FROM %s WHERE %s = ?",
                stateCols, tableName, COLUMN_KID);
        this.selectAllFullSql = String.format(
                "SELECT %s FROM %s ORDER BY %s ASC",
                fullCols, tableName, COLUMN_KID);
        this.selectByKidSql = String.format(
                "SELECT %s FROM %s WHERE %s = ?",
                fullCols, tableName, COLUMN_KID);
        this.insertSql = String.format(
                "INSERT INTO %s (%s, %s, %s, %s, %s, %s) VALUES (?, ?, ?, ?, ?, ?)",
                tableName, COLUMN_KID, COLUMN_ALG, COLUMN_STATUS,
                COLUMN_WRAPPED_MATERIAL, COLUMN_CREATED_DATE, COLUMN_MODIFIED_DATE);
        this.updateStateByKidSql = String.format(
                "UPDATE %s SET %s = ?, %s = ? WHERE %s = ?",
                tableName, COLUMN_STATUS, COLUMN_MODIFIED_DATE, COLUMN_KID);
        this.updateWrappedMaterialCasSql = String.format(
                "UPDATE %s SET %s = ?, %s = ? WHERE %s = ? AND %s = ?",
                tableName, COLUMN_WRAPPED_MATERIAL, COLUMN_MODIFIED_DATE, COLUMN_KID, COLUMN_WRAPPED_MATERIAL);
        this.deleteByKidSql = String.format(
                "DELETE FROM %s WHERE %s = ?",
                tableName, COLUMN_KID);
    }

    @Override
    public CryptoKey createKey(KeyEntry entry) {
        Objects.requireNonNull(entry, "entry must not be null");
        String canonicalAlg = validateAndNormalizeAlg(entry.alg());
        String kid = validateKid(entry.kid());

        String wrapped = this.keyProtector.wrap(canonicalAlg, kid, entry.material());
        Timestamp nowTs = Timestamp.from(Instant.now());
        try {
            this.jdbcOperations.update(this.insertSql,
                    kid, canonicalAlg, entry.status().name(), wrapped, nowTs, nowTs);
        }
        catch (DuplicateKeyException ex) {
            CryptoKey existing = loadKeyByKid(kid);
            if (existing != null && StringUtils.hasText(existing.getAlg())) {
                throw new KeyAlreadyExistsException(kid, existing.getAlg());
            }
            throw new KeyAlreadyExistsException(kid);
        }

        DefaultCryptoKey created = new DefaultCryptoKey(canonicalAlg, kid, entry.status());
        log.info("Created crypto key: alg={}, kid={}, status={}",
                created.getAlg(), created.getKid(), created.getStatus());
        return created;
    }

    @Override
    public CryptoKey generateKey(String alg, @Nullable String kid) {
        String canonicalAlg = validateAndNormalizeAlg(alg);
        String resolvedKid = validateKid(StringUtils.hasText(kid) ? kid : UUID.randomUUID().toString());

        byte[] material = this.keyMaterialGenerator.generateKeyMaterial(canonicalAlg);
        return createKey(new KeyEntry(canonicalAlg, resolvedKid, material, KeyStatus.ACTIVE));
    }

    @Override
    public @Nullable CryptoKey loadKeyByKid(String kid) {
        String validKid = validateKid(kid);
        List<StateRow> rows = this.jdbcOperations.query(
                this.selectStateByKidSql, STATE_ROW_MAPPER, validKid);
        return rows.isEmpty() ? null : toCryptoKey(rows.getFirst());
    }

    @Override
    public List<CryptoKey> listKeys(@Nullable String alg) {
        List<StateRow> rows;
        if (!StringUtils.hasText(alg)) {
            rows = this.jdbcOperations.query(this.selectAllStateSql, STATE_ROW_MAPPER);
        }
        else {
            String canonicalAlg = validateAndNormalizeAlg(alg);
            rows = this.jdbcOperations.query(this.selectStateByAlgSql, STATE_ROW_MAPPER, canonicalAlg);
        }
        return rows.stream().<CryptoKey>map(JdbcKeyManageService::toCryptoKey).toList();
    }

    @Override
    public @Nullable KeyEntry loadKeyEntryByKid(String kid) {
        String validKid = validateKid(kid);
        List<PersistedRow> rows = this.jdbcOperations.query(
                this.selectByKidSql, FULL_ROW_MAPPER, validKid);
        return rows.isEmpty() ? null : toKeyEntry(rows.getFirst());
    }

    @Override
    public void updateKey(CryptoKey key) {
        Objects.requireNonNull(key, "key must not be null");
        String kid = validateKid(key.getKid());
        KeyStatus status = key.getStatus();
        Assert.notNull(status, "status must not be null");

        DefaultCryptoKey updated = applyStateMutation(kid, key.getAlg(), status);
        log.info("Updated crypto key: alg={}, kid={}, status={}",
                updated.getAlg(), updated.getKid(), updated.getStatus());
    }

    @Override
    public void patchKey(CryptoKey key) {
        Objects.requireNonNull(key, "key must not be null");
        String kid = validateKid(key.getKid());

        DefaultCryptoKey updated = applyStateMutation(kid, key.getAlg(), key.getStatus());
        log.info("Patched crypto key: alg={}, kid={}, status={}",
                updated.getAlg(), updated.getKid(), updated.getStatus());
    }

    @Override
    public void deleteKey(String kid) {
        String validKid = validateKid(kid);
        int deleted = this.jdbcOperations.update(this.deleteByKidSql, validKid);
        if (deleted == 0) {
            throw new KeyNotFoundException(validKid);
        }
        log.info("Deleted crypto key: kid={}", validKid);
    }

    @Override
    public int rewrapKeys() {
        List<PersistedRow> rows = this.jdbcOperations.query(this.selectAllFullSql, FULL_ROW_MAPPER);
        int count = 0;
        for (PersistedRow row : rows) {
            if (!this.keyProtector.needsRewrap(row.wrappedMaterial())) {
                continue;
            }
            String rewrappedMaterial = this.keyProtector.rewrap(
                    row.alg(), row.kid(), row.wrappedMaterial());
            Timestamp nowTs = Timestamp.from(Instant.now());
            int updated = this.jdbcOperations.update(this.updateWrappedMaterialCasSql,
                    rewrappedMaterial, nowTs, row.kid(), row.wrappedMaterial());
            if (updated > 0) {
                count++;
            }
        }
        log.info("Re-wrapped {} crypto key(s) under current active master key", count);
        return count;
    }

    private DefaultCryptoKey applyStateMutation(String kid,
                                                @Nullable String requestedAlg,
                                                @Nullable KeyStatus status) {
        String normalizedRequestedAlg = StringUtils.hasText(requestedAlg)
                ? validateAndNormalizeAlg(requestedAlg)
                : null;

        List<StateRow> byKid = this.jdbcOperations.query(
                this.selectStateByKidSql, STATE_ROW_MAPPER, kid);
        if (byKid.isEmpty()) {
            throw new KeyNotFoundException(kid);
        }
        StateRow current = byKid.getFirst();
        if (normalizedRequestedAlg != null && !current.alg().equals(normalizedRequestedAlg)) {
            throw new IllegalArgumentException("Key algorithm is immutable: key '" + kid
                    + "' belongs to '" + current.alg() + "', not '" + normalizedRequestedAlg + "'");
        }

        KeyStatus effectiveStatus = status != null ? status : current.status();
        if (effectiveStatus != current.status()) {
            Timestamp nowTs = Timestamp.from(Instant.now());
            int updated = this.jdbcOperations.update(this.updateStateByKidSql,
                    effectiveStatus.name(), nowTs, kid);
            if (updated == 0) {
                throw new KeyNotFoundException(kid);
            }
        }
        return new DefaultCryptoKey(current.alg(), kid, effectiveStatus);
    }

    private static DefaultCryptoKey toCryptoKey(StateRow row) {
        return new DefaultCryptoKey(row.alg(), row.kid(), row.status());
    }

    private KeyEntry toKeyEntry(PersistedRow row) {
        byte[] unwrapped = this.keyProtector.unwrap(row.alg(), row.kid(), row.wrappedMaterial());
        return new KeyEntry(row.alg(), row.kid(), unwrapped, row.status());
    }

    static String validateAndNormalizeAlg(String alg) {
        Assert.hasText(alg, "alg must not be blank");
        if (alg.length() > MAX_ALG_LENGTH) {
            throw new IllegalArgumentException("alg exceeds maximum length of " + MAX_ALG_LENGTH + " characters");
        }
        for (int i = 0; i < alg.length(); i++) {
            char c = alg.charAt(i);
            if (c <= 0x1F || c == 0x7F || Character.isWhitespace(c)) {
                throw new IllegalArgumentException("alg must not contain whitespace or control characters");
            }
        }
        return alg.toUpperCase(Locale.ROOT);
    }

    static String validateKid(@Nullable String kid) {
        Assert.hasText(kid, "kid must not be blank");
        String nonNullKid = Objects.requireNonNull(kid);
        if (nonNullKid.length() > MAX_KID_LENGTH) {
            throw new IllegalArgumentException("kid exceeds maximum length of " + MAX_KID_LENGTH + " characters");
        }
        for (int i = 0; i < nonNullKid.length(); i++) {
            char c = nonNullKid.charAt(i);
            if (c <= 0x1F || c == 0x7F || c == '/' || Character.isWhitespace(c)) {
                throw new IllegalArgumentException("kid must not contain whitespace, '/' or control characters");
            }
        }
        return nonNullKid;
    }
}

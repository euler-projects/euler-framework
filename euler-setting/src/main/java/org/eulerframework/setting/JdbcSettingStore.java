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
package org.eulerframework.setting;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.util.Assert;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Pure {@code spring-jdbc} ({@link JdbcOperations}) implementation of
 * {@link SettingStore} persisting runtime settings in a relational database
 * table (default {@link #DEFAULT_TABLE_NAME} / {@code sys_setting}), modelled
 * after Spring Authorization Server's {@code JdbcOAuth2AuthorizationService}.
 *
 * <p>Relies exclusively on atomic single-row SQL statements and the composite
 * primary key {@code (namespace, setting_key)} rather than programmatic
 * {@code TransactionOperations}, keeping dependencies minimal and avoiding any
 * coupling to {@code PlatformTransactionManager} / JPA
 * {@code EntityManagerFactory} initialization cycles (while still transparently
 * participating in ambient Spring transactions via {@code JdbcTemplate}).
 *
 * <pre>{@code
 * CREATE TABLE sys_setting (
 *     namespace     VARCHAR(128) NOT NULL,
 *     setting_key   VARCHAR(128) NOT NULL,
 *     setting_value TEXT         NOT NULL,
 *     created_date  DATETIME(3)  NOT NULL,
 *     modified_date DATETIME(3)  NOT NULL,
 *     PRIMARY KEY (namespace, setting_key)
 * );
 * }</pre>
 */
public class JdbcSettingStore implements SettingStore {

    public static final String DEFAULT_TABLE_NAME = "sys_setting";

    private static final int MAX_UPSERT_ATTEMPTS = 2;
    private static final Logger log = LoggerFactory.getLogger(JdbcSettingStore.class);
    private static final Pattern SAFE_TABLE_NAME = Pattern.compile(
            "[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");

    // @formatter:off
    private static final String COLUMN_NAMESPACE     = "namespace";
    private static final String COLUMN_SETTING_KEY   = "setting_key";
    private static final String COLUMN_SETTING_VALUE = "setting_value";
    private static final String COLUMN_CREATED_DATE  = "created_date";
    private static final String COLUMN_MODIFIED_DATE = "modified_date";
    // @formatter:on

    private static final RowMapper<SettingEntry> ENTRY_ROW_MAPPER = (rs, rowNum) -> new SettingEntry(
            rs.getString(COLUMN_NAMESPACE),
            rs.getString(COLUMN_SETTING_KEY),
            rs.getString(COLUMN_SETTING_VALUE));

    private final JdbcOperations jdbcOperations;

    private final String selectByIdSql;
    private final String selectByNamespaceSql;
    private final String insertSql;
    private final String updateByIdSql;
    private final String deleteByIdSql;

    public JdbcSettingStore(JdbcOperations jdbcOperations) {
        this(jdbcOperations, DEFAULT_TABLE_NAME);
    }

    public JdbcSettingStore(JdbcOperations jdbcOperations, String tableName) {
        this.jdbcOperations = Objects.requireNonNull(jdbcOperations, "jdbcOperations must not be null");
        Assert.hasText(tableName, "tableName must not be blank");
        if (!SAFE_TABLE_NAME.matcher(tableName).matches()) {
            throw new IllegalArgumentException("Invalid SQL table identifier: " + tableName);
        }

        String cols = String.join(", ", COLUMN_NAMESPACE, COLUMN_SETTING_KEY, COLUMN_SETTING_VALUE);
        this.selectByIdSql = String.format(
                "SELECT %s FROM %s WHERE %s = ? AND %s = ?",
                cols, tableName, COLUMN_NAMESPACE, COLUMN_SETTING_KEY);
        this.selectByNamespaceSql = String.format(
                "SELECT %s FROM %s WHERE %s = ? ORDER BY %s ASC",
                cols, tableName, COLUMN_NAMESPACE, COLUMN_SETTING_KEY);
        this.insertSql = String.format(
                "INSERT INTO %s (%s, %s, %s, %s, %s) VALUES (?, ?, ?, ?, ?)",
                tableName, COLUMN_NAMESPACE, COLUMN_SETTING_KEY, COLUMN_SETTING_VALUE,
                COLUMN_CREATED_DATE, COLUMN_MODIFIED_DATE);
        this.updateByIdSql = String.format(
                "UPDATE %s SET %s = ?, %s = ? WHERE %s = ? AND %s = ?",
                tableName, COLUMN_SETTING_VALUE, COLUMN_MODIFIED_DATE,
                COLUMN_NAMESPACE, COLUMN_SETTING_KEY);
        this.deleteByIdSql = String.format(
                "DELETE FROM %s WHERE %s = ? AND %s = ?",
                tableName, COLUMN_NAMESPACE, COLUMN_SETTING_KEY);
    }

    @Override
    public @Nullable SettingEntry find(String namespace, String key) {
        SettingId id = new SettingId(namespace, key);
        List<SettingEntry> rows = this.jdbcOperations.query(
                this.selectByIdSql, ENTRY_ROW_MAPPER, id.namespace(), id.key());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    @Override
    public List<SettingEntry> findByNamespace(String namespace) {
        SettingId.validateNamespace(namespace);
        return this.jdbcOperations.query(this.selectByNamespaceSql, ENTRY_ROW_MAPPER, namespace);
    }

    @Override
    public boolean putIfAbsent(String namespace, String key, String rawValue) {
        SettingId id = new SettingId(namespace, key);
        Assert.notNull(rawValue, "rawValue must not be null");

        Timestamp nowTs = Timestamp.from(Instant.now());
        try {
            this.jdbcOperations.update(this.insertSql,
                    id.namespace(), id.key(), rawValue, nowTs, nowTs);
            return true;
        }
        catch (DuplicateKeyException ex) {
            log.debug("Setting ({}, {}) already exists in store, skipping insert-if-absent",
                    id.namespace(), id.key());
            return false;
        }
    }

    @Override
    public SettingEntry put(String namespace, String key, String rawValue) {
        SettingId id = new SettingId(namespace, key);
        Assert.notNull(rawValue, "rawValue must not be null");

        for (int attempt = 1; attempt <= MAX_UPSERT_ATTEMPTS; attempt++) {
            Timestamp nowTs = Timestamp.from(Instant.now());
            int updated = this.jdbcOperations.update(this.updateByIdSql,
                    rawValue, nowTs, id.namespace(), id.key());
            if (updated > 0) {
                return new SettingEntry(id.namespace(), id.key(), rawValue);
            }
            try {
                this.jdbcOperations.update(this.insertSql,
                        id.namespace(), id.key(), rawValue, nowTs, nowTs);
                return new SettingEntry(id.namespace(), id.key(), rawValue);
            }
            catch (DuplicateKeyException ex) {
                log.debug("Concurrent insert detected on setting ({}, {}) during put (attempt {}), retrying update",
                        id.namespace(), id.key(), attempt);
            }
        }

        Timestamp nowTs = Timestamp.from(Instant.now());
        int updated = this.jdbcOperations.update(this.updateByIdSql,
                rawValue, nowTs, id.namespace(), id.key());
        if (updated == 0) {
            throw new IllegalStateException("Failed to upsert setting (" + id.namespace()
                    + ", " + id.key() + ") due to concurrent modification");
        }
        return new SettingEntry(id.namespace(), id.key(), rawValue);
    }

    @Override
    public boolean delete(String namespace, String key) {
        SettingId id = new SettingId(namespace, key);
        return this.jdbcOperations.update(this.deleteByIdSql, id.namespace(), id.key()) > 0;
    }
}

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

import org.springframework.util.Assert;

/**
 * Raw serialized setting entry persisted by a {@link SettingStore}.
 *
 * <p>Persistence-layer audit fields (such as {@code createdDate} and
 * {@code modifiedDate}) are intentionally excluded from this core record so
 * non-relational or remote configuration backends remain free of RDBMS
 * assumptions.
 *
 * @param namespace logical module or domain namespace
 * @param key       setting key within {@code namespace}
 * @param value     serialized raw string value (never {@code null})
 */
public record SettingEntry(String namespace, String key, String value) {

    public SettingEntry {
        SettingId.validateNamespace(namespace);
        SettingId.validateKey(key);
        Assert.notNull(value, "value must not be null");
    }
}

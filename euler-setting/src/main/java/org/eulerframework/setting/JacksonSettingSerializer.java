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
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.util.Objects;

/**
 * Default JSON-based {@link SettingSerializer} backed by Jackson 3
 * {@link JsonMapper}, supporting scalars, Java records, and POJOs out of the
 * box while tolerating unknown properties during rolling schema upgrades.
 */
public class JacksonSettingSerializer implements SettingSerializer {

    private final JsonMapper jsonMapper;

    public JacksonSettingSerializer() {
        this(JsonMapper.builder()
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build());
    }

    public JacksonSettingSerializer(JsonMapper jsonMapper) {
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper must not be null");
    }

    @Override
    public String serialize(Object value) {
        Assert.notNull(value, "value must not be null");
        try {
            return this.jsonMapper.writeValueAsString(value);
        }
        catch (JacksonException ex) {
            throw new IllegalArgumentException(
                    "Failed to serialize setting value of type " + value.getClass().getName(), ex);
        }
    }

    @Override
    public <T> T deserialize(String rawValue, Class<T> type) {
        Assert.notNull(rawValue, "rawValue must not be null");
        Assert.notNull(type, "type must not be null");
        try {
            T parsed = this.jsonMapper.readValue(rawValue, type);
            if (parsed == null) {
                throw new IllegalStateException("Deserialized null setting value for type " + type.getName());
            }
            return parsed;
        }
        catch (JacksonException ex) {
            throw new IllegalStateException(
                    "Failed to deserialize setting value into " + type.getName(), ex);
        }
    }
}

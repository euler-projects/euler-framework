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

import com.google.common.base.Ticker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

import static org.assertj.core.api.Assertions.assertThat;

class SettingServiceAndJdbcStoreTest {

    public record SamplePolicy(boolean enabled, String algorithm, int retries) {
    }

    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:setting_test_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        new ResourceDatabasePopulator(
                new ClassPathResource("org/eulerframework/setting/sys-setting-schema.sql"))
                .execute(dataSource);
        this.jdbcTemplate = new JdbcTemplate(dataSource);
    }

    @Test
    void jdbcStoreSupportsTypedRecordsScalarsPutIfAbsentLocalEvictionAndMultiNodeTtlConvergence() {
        JdbcSettingStore sharedStore = new JdbcSettingStore(this.jdbcTemplate);
        ManualTicker tickerA = new ManualTicker();
        ManualTicker tickerB = new ManualTicker();

        DefaultSettingService nodeA = new DefaultSettingService(
                sharedStore, new JacksonSettingSerializer(), new LocalSettingChangeNotifier(),
                Duration.ofSeconds(5), 256L, tickerA);
        DefaultSettingService nodeB = new DefaultSettingService(
                sharedStore, new JacksonSettingSerializer(), new LocalSettingChangeNotifier(),
                Duration.ofSeconds(5), 256L, tickerB);

        SamplePolicy fallback = new SamplePolicy(false, "NONE", 0);
        assertThat(nodeA.get("demo.ns", "policy", SamplePolicy.class)).isNull();
        assertThat(nodeB.getOrDefault("demo.ns", "policy", SamplePolicy.class, fallback)).isEqualTo(fallback);

        // First putIfAbsent inserts; second putIfAbsent preserves existing value
        SamplePolicy seeded = new SamplePolicy(true, "A256GCM", 3);
        assertThat(nodeA.putIfAbsent("demo.ns", "policy", seeded)).isTrue();
        assertThat(nodeA.putIfAbsent("demo.ns", "policy", new SamplePolicy(false, "IGNORED", 99))).isFalse();

        // Node A invalidated its local cache immediately on putIfAbsent
        assertThat(nodeA.get("demo.ns", "policy", SamplePolicy.class)).isEqualTo(seeded);
        // Node B's getDirect sees the DB update immediately, while cached get converges after 5s TTL
        assertThat(nodeB.getDirect("demo.ns", "policy", SamplePolicy.class)).isEqualTo(seeded);
        assertThat(nodeB.get("demo.ns", "policy", SamplePolicy.class)).isNull();
        tickerB.advance(Duration.ofSeconds(6));
        assertThat(nodeB.get("demo.ns", "policy", SamplePolicy.class)).isEqualTo(seeded);

        // Scalar settings and namespace listing
        nodeA.put("demo.ns", "allow-signup", Boolean.TRUE);
        assertThat(nodeA.get("demo.ns", "allow-signup", Boolean.class)).isTrue();
        assertThat(sharedStore.findByNamespace("demo.ns")).extracting(SettingEntry::key)
                .containsExactly("allow-signup", "policy");

        // Update and delete
        SamplePolicy updated = new SamplePolicy(true, "A128GCM", 5);
        nodeA.put("demo.ns", "policy", updated);
        assertThat(nodeA.get("demo.ns", "policy", SamplePolicy.class)).isEqualTo(updated);
        assertThat(nodeB.getDirect("demo.ns", "policy", SamplePolicy.class)).isEqualTo(updated);

        assertThat(nodeA.delete("demo.ns", "policy")).isTrue();
        assertThat(nodeA.delete("demo.ns", "policy")).isFalse();
        assertThat(nodeA.get("demo.ns", "policy", SamplePolicy.class)).isNull();
    }

    @Test
    void supportsCustomSettingStoreAndDistributedBroadcastSettingChangeNotifier() {
        InMemorySettingStore customStore = new InMemorySettingStore();
        InMemoryBusNotifier sharedBus = new InMemoryBusNotifier();
        ManualTicker frozenTicker = new ManualTicker();

        // 1-hour TTL with frozen clock: peer invalidation works instantly via shared SettingChangeNotifier!
        DefaultSettingService nodeA = new DefaultSettingService(
                customStore, new JacksonSettingSerializer(), sharedBus,
                Duration.ofHours(1), 256L, frozenTicker);
        DefaultSettingService nodeB = new DefaultSettingService(
                customStore, new JacksonSettingSerializer(), sharedBus,
                Duration.ofHours(1), 256L, frozenTicker);

        nodeA.put("site", "title", "Euler v1");
        assertThat(nodeB.get("site", "title", String.class)).isEqualTo("Euler v1");

        nodeA.put("site", "title", "Euler v2");
        // Clock did NOT advance at all, yet Node B received instant eviction from sharedBus!
        assertThat(nodeB.get("site", "title", String.class)).isEqualTo("Euler v2");
    }

    private static final class InMemoryBusNotifier implements SettingChangeNotifier {

        private final List<BiConsumer<String, String>> subscribers = new CopyOnWriteArrayList<>();

        @Override
        public void subscribe(BiConsumer<String, String> listener) {
            this.subscribers.add(listener);
        }

        @Override
        public void publishChange(String namespace, String key) {
            for (BiConsumer<String, String> subscriber : this.subscribers) {
                subscriber.accept(namespace, key);
            }
        }
    }

    private static final class ManualTicker extends Ticker {

        private final AtomicLong nanos = new AtomicLong();

        @Override
        public long read() {
            return this.nanos.get();
        }

        void advance(Duration duration) {
            this.nanos.addAndGet(duration.toNanos());
        }
    }
}

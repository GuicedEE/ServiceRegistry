// SPDX-License-Identifier: Apache-2.0
package com.guicedee.service.registry.test;

import com.guicedee.client.IGuiceContext;
import com.guicedee.service.registry.IServiceRegistryProvider;
import com.guicedee.service.registry.ServiceEntry;
import com.guicedee.service.registry.ServiceRegistry;
import com.guicedee.service.registry.ServiceStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

public class ServiceRegistryResetTest {
    @Test
    void rediscoversRotatedEndpointAndPreservesCallerEntry() throws Exception {
        var context = IGuiceContext.instance();
        String oldMode = System.setProperty("GUICEDEE_DISCOVERY_MODE", "spi");
        var borrowed = entry("reset-caller", 19080);
        try {
            ServiceRegistry.register(borrowed);
            ServiceRegistry.register(entry("reset-overridden", 19086));
            ServiceRegistry.register(entry("reset-instance", 19087, Map.of("revision", "caller")));
            Fixture.entries = List.of(entry("reset-stable", 19081), entry("reset-a-only", 19082),
                    entry("reset-overridden", 19084), entry("reset-replaced", 19085),
                    entry("reset-instance", 19088, Map.of("revision", "managed")));
            start(context);
            assertEquals("http://127.0.0.1:19081", ServiceRegistry.url("reset-stable"));
            assertTrue(ServiceRegistry.get("reset-a-only").isPresent());
            assertEquals("http://127.0.0.1:19084", ServiceRegistry.url("reset-overridden"));
            assertEquals(2, ServiceRegistry.instances("reset-instance").size());
            ServiceRegistry.register(entry("reset-replaced", 19089));
            ServiceRegistry.updateStatus("reset-a-only", ServiceStatus.UP);
            ServiceRegistry.registerAlias("reset-alias", borrowed.name());
            ServiceRegistry.registerDiscoveredAlias("reset-alias", "reset-a-only");
            assertEquals("http://127.0.0.1:19082", ServiceRegistry.url("reset-alias"));
            context.destroy();
            assertEquals(borrowed.url(), ServiceRegistry.url("reset-caller"));
            assertTrue(ServiceRegistry.get("reset-a-only").isEmpty());
            assertEquals("http://127.0.0.1:19086", ServiceRegistry.url("reset-overridden"));
            assertEquals("http://127.0.0.1:19089", ServiceRegistry.url("reset-replaced"));
            assertEquals(List.of("caller"), ServiceRegistry.instances("reset-instance").stream()
                    .map(ServiceEntry::revision).toList());
            assertEquals(borrowed.url(), ServiceRegistry.url("reset-alias"));

            Fixture.entries = List.of(entry("reset-stable", 19083));
            start(context);
            assertEquals("http://127.0.0.1:19083", ServiceRegistry.url("reset-stable"));
            assertEquals(borrowed.url(), ServiceRegistry.url("reset-caller"));
            assertTrue(ServiceRegistry.get("reset-a-only").isEmpty());
            context.destroy();
            assertTrue(ServiceRegistry.get("reset-stable").isEmpty());
            assertEquals(borrowed.url(), ServiceRegistry.url("reset-alias"));
        } finally {
            context.destroy();
            Fixture.entries = List.of();
            ServiceRegistry.clear();
            if (oldMode == null) System.clearProperty("GUICEDEE_DISCOVERY_MODE");
            else System.setProperty("GUICEDEE_DISCOVERY_MODE", oldMode);
        }
    }

    private static void start(IGuiceContext context) throws Exception {
        IGuiceContext.registerModule(ServiceRegistryResetTest.class);
        context.inject();
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static ServiceEntry entry(String name, int port) {
        return entry(name, port, Map.of());
    }

    private static ServiceEntry entry(String name, int port, Map<String, String> metadata) {
        return new ServiceEntry(name, "http://127.0.0.1:" + port, "/ready",
                ServiceStatus.UNKNOWN, Instant.now(), metadata);
    }

    public static final class Fixture implements IServiceRegistryProvider<Fixture> {
        static volatile List<ServiceEntry> entries = List.of();

        @Override
        public List<ServiceEntry> discover() {
            return entries;
        }

        @Override
        public String providerId() {
            return "reset-fixture";
        }
    }
}

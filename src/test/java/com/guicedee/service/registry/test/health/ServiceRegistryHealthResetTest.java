// SPDX-License-Identifier: Apache-2.0
package com.guicedee.service.registry.test.health;

import com.guicedee.client.IGuiceContext;
import com.guicedee.service.registry.IServiceStatusChangeListener;
import com.guicedee.service.registry.ServiceEntry;
import com.guicedee.service.registry.ServiceRegistry;
import com.guicedee.service.registry.ServiceStatus;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Health polling across destroy and re-init against loopback peers. Generation A polls its own peers and a
 * refused endpoint (building up failure backoff); generation B rotates every endpoint. The caller's entry, its
 * own status listener and its own peer must be untouched by the teardown, and nothing may poll A's endpoints
 * once A is destroyed.
 */
public class ServiceRegistryHealthResetTest {
    @Test
    void healthPollingStopsAtDestroyAndRotatesEndpointsWithoutStaleBackoff() throws Exception {
        var context = IGuiceContext.instance();
        var previous = new HashMap<String, String>();
        var peerA = new Peer();
        var peerB = new Peer();
        var peerCaller = new Peer();
        var peerAOnly = new Peer();
        var events = new CopyOnWriteArrayList<String>();
        var listener = new Recorder(events);
        try {
            set(previous, "GUICEDEE_DISCOVERY_MODE", "spi");
            // A refused endpoint: 127.0.0.1 port 1 refuses immediately, so failures accumulate within seconds.
            set(previous, "HEALTH_FLAKY_URL", "http://127.0.0.1:1");
            set(previous, "HEALTH_RESET_URL", peerA.url());
            set(previous, "HEALTH_A_ONLY_URL", peerAOnly.url());
            ServiceRegistry.register(new ServiceEntry("health-caller", peerCaller.url(), "/h", ServiceStatus.UNKNOWN,
                    Instant.now(), Map.of()));
            ServiceRegistry.addStatusChangeListener(listener);

            HealthResetFixtures.Index.select(HealthResetFixtures.GenerationA.class);
            start(context);
            await("A polled", () -> peerA.hits.get() > 0 && peerAOnly.hits.get() > 0 && peerCaller.hits.get() > 0);
            await("A UP", () -> status("health-reset") == ServiceStatus.UP);
            // Let the refused endpoint fail repeatedly so the backoff counter is above the retry threshold.
            await("flaky backoff", () -> ServiceRegistry.get("health-flaky").map(e -> e.status() == ServiceStatus.DOWN)
                    .orElse(false));
            Thread.sleep(3500);

            context.destroy();
            assertTrue(ServiceRegistry.get("health-reset").isEmpty(), "A's advertisement is withdrawn");
            assertTrue(ServiceRegistry.get("health-a-only").isEmpty());
            assertTrue(ServiceRegistry.get("health-flaky").isEmpty());
            assertTrue(ServiceRegistry.get("health-caller").isPresent(), "caller entry survives destroy");
            Thread.sleep(300); // allow an in-flight probe issued just before cancellation to land
            int aHits = peerA.hits.get(), aOnlyHits = peerAOnly.hits.get(), callerHits = peerCaller.hits.get();
            Thread.sleep(2500); // more than two polling intervals
            assertEquals(aHits, peerA.hits.get(), "no polling of A after destroy");
            assertEquals(aOnlyHits, peerAOnly.hits.get(), "no polling of the A-only peer after destroy");
            assertEquals(callerHits, peerCaller.hits.get(), "no polling of caller peer while destroyed");
            assertTrue(ServiceRegistry.get("health-reset").isEmpty(), "late probe must not resurrect A");

            System.setProperty("HEALTH_RESET_URL", peerB.url());
            System.setProperty("HEALTH_FLAKY_URL", peerB.url());
            HealthResetFixtures.Index.select(HealthResetFixtures.GenerationB.class);
            start(context);
            // The initial probe runs at start. Stale backoff from A's refused endpoint would defer it several intervals.
            await(1500, "B flaky name probed immediately", () -> status("health-flaky") == ServiceStatus.UP);
            await("B UP", () -> status("health-reset") == ServiceStatus.UP);
            assertEquals(peerB.url(), ServiceRegistry.url("health-reset"));
            assertTrue(ServiceRegistry.get("health-a-only").isEmpty(), "A-only service is not advertised by B");
            assertEquals(aHits, peerA.hits.get(), "B never contacts A's endpoint");
            assertEquals(aOnlyHits, peerAOnly.hits.get());
            await("caller entry polled again", () -> peerCaller.hits.get() > callerHits);
            assertTrue(events.stream().anyMatch(e -> e.startsWith("health-reset:") && e.endsWith("->UP")),
                    "caller listener survives re-init and observes B: " + events);

            context.destroy();
            assertTrue(ServiceRegistry.get("health-reset").isEmpty());
            assertTrue(ServiceRegistry.get("health-caller").isPresent());
            assertEquals(List.of("health-caller"), List.copyOf(ServiceRegistry.all().keySet()));
        } finally {
            try {
                context.destroy();
            } finally {
                HealthResetFixtures.Index.select();
                ServiceRegistry.removeStatusChangeListener(listener);
                ServiceRegistry.clear();
                peerA.close();
                peerB.close();
                peerCaller.close();
                peerAOnly.close();
                previous.forEach((key, value) -> {
                    if (value == null) System.clearProperty(key);
                    else System.setProperty(key, value);
                });
            }
        }
    }

    private static final class Recorder implements IServiceStatusChangeListener<Recorder> {
        private final List<String> events;

        Recorder(List<String> events) {
            this.events = events;
        }

        @Override
        public void onStatusChange(String name, ServiceStatus from, ServiceStatus to, ServiceEntry entry) {
            events.add(name + ":" + from + "->" + to);
        }
    }

    private static ServiceStatus status(String name) {
        return ServiceRegistry.get(name).map(ServiceEntry::status).orElse(null);
    }

    private static void set(Map<String, String> original, String key, String value) {
        original.put(key, System.setProperty(key, value));
    }

    private static void start(IGuiceContext context) throws Exception {
        IGuiceContext.registerModule(ServiceRegistryHealthResetTest.class);
        context.inject();
        context.getLoadingFinished().toCompletionStage().toCompletableFuture().get(20, TimeUnit.SECONDS);
    }

    private static void await(String what, BooleanSupplier condition) throws Exception {
        await(10_000, what, condition);
    }

    private static void await(long millis, String what, BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) fail("Timed out waiting for: " + what);
            Thread.sleep(25);
        }
    }

    /** Loopback health peer counting requests. */
    private static final class Peer {
        final AtomicInteger hits = new AtomicInteger();
        final HttpServer server;

        Peer() throws Exception {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/h", exchange -> {
                hits.incrementAndGet();
                byte[] body = "{\"status\":\"UP\",\"checks\":[]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
        }

        String url() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void close() {
            server.stop(0);
        }
    }
}

// SPDX-License-Identifier: Apache-2.0
package com.guicedee.service.registry.test.health;

import com.guicedee.client.services.IGuiceDiscovery;
import com.guicedee.service.registry.RegisteredService;
import com.guicedee.service.registry.ServiceRegistryOptions;

import java.util.Collection;
import java.util.List;

/**
 * Declarations selected per generation by {@link ServiceRegistryHealthResetTest}. They live in their own package
 * so the unrelated declarations in the parent test package are never registered. Endpoints are placeholders that
 * the test rotates between generations.
 */
public final class HealthResetFixtures {
    private HealthResetFixtures() {}

    @ServiceRegistryOptions(healthCheckInterval = 1, healthPath = "/h", registerSelf = false, useHttps = false)
    @RegisteredService(name = "health-reset", url = "${HEALTH_RESET_URL}", healthPath = "/h")
    @RegisteredService(name = "health-flaky", url = "${HEALTH_FLAKY_URL}", healthPath = "/h")
    @RegisteredService(name = "health-a-only", url = "${HEALTH_A_ONLY_URL}", healthPath = "/h")
    public static final class GenerationA {}

    @ServiceRegistryOptions(healthCheckInterval = 1, healthPath = "/h", registerSelf = false, useHttps = false)
    @RegisteredService(name = "health-reset", url = "${HEALTH_RESET_URL}", healthPath = "/h")
    @RegisteredService(name = "health-flaky", url = "${HEALTH_FLAKY_URL}", healthPath = "/h")
    public static final class GenerationB {}

    public static final class Index implements IGuiceDiscovery<Index> {
        static volatile List<Class<?>> selected = List.of();

        public static void select(Class<?>... types) {
            selected = List.of(types);
        }

        @Override
        public Collection<Class<?>> classes() {
            return selected;
        }
    }
}

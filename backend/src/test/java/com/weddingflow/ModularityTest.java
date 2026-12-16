package com.weddingflow;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.modulith.ApplicationModule;
import org.springframework.modulith.core.ApplicationModules;

/**
 * Module structure (HLD §4–§5, LLD §11.2 R1 and R2).
 */
class ModularityTest {

    private static final ApplicationModules MODULES = ApplicationModules.of(WeddingFlowApplication.class);

    /**
     * Allowed dependencies per module: HLD §5.1 plus the shared modules {@code shared} and
     * {@code platform} (arrows to those two are omitted from the HLD diagram).
     */
    private static final Map<String, Set<String>> HLD_ALLOWED_DEPENDENCIES = Map.ofEntries(
            Map.entry("shared", Set.of()),
            Map.entry("platform", Set.of("shared")),
            Map.entry("notification", Set.of("shared", "platform")),
            Map.entry("audit", Set.of("shared", "platform")),
            Map.entry("identity", Set.of("audit", "shared", "platform")),
            Map.entry("wedding", Set.of("identity", "notification", "audit", "shared", "platform")),
            Map.entry("guest", Set.of("wedding", "audit", "shared", "platform")),
            Map.entry("invitation", Set.of("guest", "wedding", "notification", "audit", "shared", "platform")),
            Map.entry("seating", Set.of("guest", "invitation", "wedding", "audit", "shared", "platform")),
            Map.entry("dashboard", Set.of("wedding", "guest", "invitation", "seating", "audit", "shared", "platform")));

    /** R1 + R2: no cycles, no access to other modules' internals, only declared dependencies. */
    @Test
    void verifiesModuleStructure() {
        MODULES.verify();
    }

    @Test
    void detectsExactlyTheModulesOfHld() {
        Set<String> detected = MODULES.stream()
                .map(module -> module.getIdentifier().toString())
                .collect(Collectors.toSet());

        assertThat(detected).isEqualTo(HLD_ALLOWED_DEPENDENCIES.keySet());
    }

    @Test
    void sharedAndPlatformAreSharedModules() {
        Set<String> shared = MODULES.getSharedModules().stream()
                .map(module -> module.getIdentifier().toString())
                .collect(Collectors.toSet());

        assertThat(shared).containsExactlyInAnyOrder("shared", "platform");
    }

    static Set<String> moduleNames() {
        return HLD_ALLOWED_DEPENDENCIES.keySet();
    }

    /** Guards the {@code package-info.java} declarations against drift from HLD §5.1 (R2). */
    @ParameterizedTest
    @MethodSource("moduleNames")
    void declaredAllowedDependenciesMatchHld(String module) throws ClassNotFoundException {
        ApplicationModule annotation = Class.forName("com.weddingflow." + module + ".package-info")
                .getAnnotation(ApplicationModule.class);

        assertThat(annotation).as("@ApplicationModule on %s", module).isNotNull();
        assertThat(Set.copyOf(Arrays.asList(annotation.allowedDependencies())))
                .isEqualTo(HLD_ALLOWED_DEPENDENCIES.get(module));
    }
}

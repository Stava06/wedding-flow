package com.weddingflow.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.modulith.test.ApplicationModuleTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.weddingflow.identity.internal.app.UserProvisioning;
import com.weddingflow.identity.internal.domain.OidcIdentity;
import com.weddingflow.shared.DomainProblem;
import com.weddingflow.shared.ProblemType;
import com.weddingflow.shared.TenantContext;
import com.weddingflow.shared.UserId;
import com.weddingflow.support.AbstractPostgresIT;
import com.weddingflow.support.RuntimeRoleGuard;
import com.weddingflow.support.TestBeans;

/**
 * The identity module bootstrapped alone (LLD §11.3, {@code @ApplicationModuleTest} STANDALONE:
 * identity plus the shared modules), exercised through its public API only.
 */
@ApplicationModuleTest
@ActiveProfiles("test")
@Import({RuntimeRoleGuard.class, TestBeans.class})
class IdentityModuleIT {

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        AbstractPostgresIT.register(registry);
    }

    @Autowired
    ApplicationContext context;

    @Autowired
    UserProvisioning provisioning;

    @Autowired
    Workspaces workspaces;

    @Autowired
    UserProfiles profiles;

    @Autowired
    TenantContext tenant;

    @AfterEach
    void clearTenant() {
        tenant.clear();
    }

    @Test
    void bootsWithoutOtherBusinessModules() {
        assertThat(context.getBeanNamesForType(Workspaces.class)).hasSize(1);
        assertThat(context.getBeanDefinitionNames())
                .noneMatch(name -> context.getType(name) != null
                        && context.getType(name).getPackageName().startsWith("com.weddingflow.wedding"));
    }

    @Test
    void publicApiReturnsTheProvisionedProfileAndPersonalWorkspace() {
        UserId user = provisioning.ensureProvisioned(OidcIdentity.fromClaims(
                "https://issuer.example/realms/weddingflow", "module-" + UUID.randomUUID(),
                "module@example.test", true, "Module User", "he"));

        tenant.bindUser(user);     // as the request filter does (LLD §6.1); RLS keys workspaces by it
        UserProfile profile = profiles.profileOf(user);
        assertThat(profile.id()).isEqualTo(user);
        assertThat(profile.displayName()).contains("Module User");
        assertThat(profile.email()).contains("module@example.test");
        assertThat(profile.emailVerified()).isTrue();
        assertThat(profile.locale()).isEqualTo("he");

        WorkspaceSummary personal = workspaces.workspacesOf(user).getFirst();
        assertThat(personal.id()).isEqualTo(workspaces.personalWorkspaceOf(user));
        assertThat(personal.kind()).isEqualTo(WorkspaceKind.PERSONAL);
        assertThat(personal.role()).isEqualTo(WorkspaceRole.OWNER);
        assertThat(personal.name()).isEqualTo("Personal workspace");
        assertThat(workspaces.workspacesOf(user)).containsExactly(personal);
    }

    @Test
    void unknownUserIsUnauthenticated() {
        assertThatThrownBy(() -> profiles.profileOf(new UserId(UUID.randomUUID())))
                .isInstanceOfSatisfying(DomainProblem.class,
                        e -> assertThat(e.type()).isEqualTo(ProblemType.UNAUTHENTICATED));
    }
}

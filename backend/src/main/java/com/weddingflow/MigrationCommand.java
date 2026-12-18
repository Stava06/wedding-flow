package com.weddingflow;

import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;

/**
 * The one-shot {@code migrate} step of the stack and the demo (ADR-008 decision 4, MIGRATIONS
 * §5.3): the same image, started with the argument {@code migrate}, runs Flyway as
 * {@code wf_owner} and exits; the long-running app then starts with Flyway off and only
 * {@code wf_app} credentials.
 *
 * <p>Only Flyway's auto-configuration is loaded, with the {@code spring.flyway.*} settings of
 * {@code application.yml} (schemas, history table, {@code clean-disabled}, …) and the
 * {@code migrate} profile. Nothing else of the application starts: no web server, no runtime
 * pool, no scheduled jobs, and none of the runtime secrets ({@code WF_APP_PASSWORD}, the OIDC client
 * secret, {@code WF_TOKEN_KEYS}) are needed. A failed migration throws, so the JVM exits non-zero
 * and Compose's {@code service_completed_successfully} keeps the app from starting.
 *
 * <p>Deliberately not a {@code @Configuration}: component scanning of the application never picks
 * it up.
 */
@ImportAutoConfiguration(FlywayAutoConfiguration.class)
final class MigrationCommand {

    /** The first program argument that selects this command instead of the application. */
    static final String COMMAND = "migrate";

    /** Active profile of the migration run (logs, profile-specific settings). */
    static final String PROFILE = "migrate";

    private MigrationCommand() {
    }

    /** Runs the migration and returns the exit code of the closed context (0 on success). */
    static int run(String... args) {
        SpringApplication application = new SpringApplication(MigrationCommand.class);
        application.setMainApplicationClass(MigrationCommand.class);   // logs "Started MigrationCommand"
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setAdditionalProfiles(PROFILE);
        return SpringApplication.exit(application.run(args));
    }
}

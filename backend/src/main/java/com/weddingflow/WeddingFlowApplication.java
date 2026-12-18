package com.weddingflow;

import java.util.Arrays;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.modulith.Modulithic;

/**
 * WeddingFlow modular monolith. Modules are the direct sub-packages of this package
 * (HLD §4.1, LLD §11.1); {@code shared} and {@code platform} are shared modules.
 *
 * <p>With {@code migrate} as the first argument the process runs the Flyway migration only and
 * exits ({@link MigrationCommand}, ADR-008); otherwise it starts the application.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@Modulithic(sharedModules = {"shared", "platform"})
public class WeddingFlowApplication {

    public static void main(String[] args) {
        if (args.length > 0 && MigrationCommand.COMMAND.equals(args[0])) {
            System.exit(MigrationCommand.run(Arrays.copyOfRange(args, 1, args.length)));
        }
        SpringApplication.run(WeddingFlowApplication.class, args);
    }
}

package com.weddingflow;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.modulith.Modulithic;

/**
 * WeddingFlow modular monolith. Modules are the direct sub-packages of this package
 * (HLD §4.1, LLD §11.1); {@code shared} and {@code platform} are shared modules.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@Modulithic(sharedModules = {"shared", "platform"})
public class WeddingFlowApplication {

    public static void main(String[] args) {
        SpringApplication.run(WeddingFlowApplication.class, args);
    }
}

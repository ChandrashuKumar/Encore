package com.encore;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * The entry point of the Encore service.
 *
 * <p>{@code @SpringBootApplication} starts Spring, which looks through this package and every
 * package below it ({@code com.encore.ingest}, {@code com.encore.worker}, and so on) for
 * classes marked as components, creates them, and connects them to each other.
 *
 * <p>{@code @ConfigurationPropertiesScan} does the same for settings classes, so the
 * {@code encore.*} values in {@code application.yml} are loaded into {@code EncoreProperties}.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class EncoreApplication {

    public static void main(String[] args) {
        SpringApplication.run(EncoreApplication.class, args);
    }
}

package com.encore;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The entry point of the Encore service.
 *
 * <p>{@code @SpringBootApplication} starts Spring, which looks through this package and every
 * package below it ({@code com.encore.ingest}, {@code com.encore.worker}, and so on) for
 * classes marked as components, creates them, and connects them to each other.
 *
 * <p>{@code @ConfigurationPropertiesScan} does the same for settings classes, so the
 * {@code encore.*} values in {@code application.yml} are loaded into {@code EncoreProperties}.
 *
 * <p>{@code @EnableScheduling} turns on Spring's timer, which calls every method marked
 * {@code @Scheduled}, such as {@code FlushJob.flush()} every 10 seconds. Without it, those methods
 * are never called.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class EncoreApplication {

    public static void main(String[] args) {
        SpringApplication.run(EncoreApplication.class, args);
    }
}

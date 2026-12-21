package com.vastbase.migrator;

import com.vastbase.migrator.tui.TuiApp;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.ConfigurableApplicationContext;

@SpringBootApplication
@ConfigurationPropertiesScan
public class MigrationToolApplication {

    public static void main(String[] args) {
        if (TuiApp.isTuiRequested(args)) {
            runTui(args);
            return;
        }
        SpringApplication.run(MigrationToolApplication.class, args);
    }

    private static void runTui(String[] args) {
        SpringApplication app = new SpringApplication(MigrationToolApplication.class);
        app.setWebApplicationType(WebApplicationType.NONE);
        int exitCode;
        try (ConfigurableApplicationContext ctx = app.run(TuiApp.stripTuiArg(args))) {
            exitCode = ctx.getBean(TuiApp.class).run();
        }
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }
}

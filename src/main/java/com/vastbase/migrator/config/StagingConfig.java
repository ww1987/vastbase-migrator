package com.vastbase.migrator.config;

import com.vastbase.migrator.infra.staging.StagingManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;

@Configuration
public class StagingConfig {

    @Bean
    public StagingManager stagingManager(AppProperties props) throws IOException {
        Path staging = Paths.get(props.getStagingRoot());
        Path reports = Paths.get(props.getReportsRoot());
        return new StagingManager(staging, reports);
    }
}

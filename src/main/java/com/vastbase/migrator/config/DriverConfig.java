package com.vastbase.migrator.config;

import com.vastbase.migrator.infra.driver.DriverLoader;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Paths;

@Configuration
public class DriverConfig {

    @Bean
    public DriverLoader driverLoader(AppProperties props) {
        return new DriverLoader(Paths.get(props.getLibRoot()));
    }
}

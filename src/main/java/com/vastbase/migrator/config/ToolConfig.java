package com.vastbase.migrator.config;

import com.vastbase.migrator.infra.tool.VastbaseToolResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.nio.file.Paths;

@Configuration
public class ToolConfig {

    @Bean
    public VastbaseToolResolver vastbaseToolResolver(AppProperties props) {
        return new VastbaseToolResolver(Paths.get(props.getToolsRoot()),
                props.getVbDumpPath(), props.getVbRestorePath(), props.getGausshome());
    }
}

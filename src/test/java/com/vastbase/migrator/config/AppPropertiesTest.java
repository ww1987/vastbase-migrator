package com.vastbase.migrator.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class AppPropertiesTest {

    @Autowired
    private AppProperties appProperties;

    @Test
    void stagingRootIsBound() {
        assertThat(appProperties.getStagingRoot()).isNotBlank();
    }

    @Test
    void excludedSchemasIsBoundAndAlwaysNonNull() {
        assertThat(appProperties.getExcludedSchemas()).isNotNull();
    }
}

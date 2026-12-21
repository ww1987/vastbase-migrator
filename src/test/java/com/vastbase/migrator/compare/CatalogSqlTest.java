package com.vastbase.migrator.compare;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class CatalogSqlTest {

    @Test
    void exposesTenDimensionSqlsWithCatalogTables() {
        assertThat(CatalogSql.TABLE).contains("SELECT").contains("pg_class").contains("pg_attribute");
        assertThat(CatalogSql.CONSTRAINT).contains("pg_constraint");
        assertThat(CatalogSql.INDEX).contains("pg_index").contains("pg_get_indexdef");
        assertThat(CatalogSql.SEQUENCE).contains("pg_sequence_parameters");
        assertThat(CatalogSql.VIEW).contains("pg_class").contains("pg_get_viewdef");
        assertThat(CatalogSql.FUNCTION).contains("pg_proc").contains("pg_get_functiondef");
        assertThat(CatalogSql.TRIGGER).contains("pg_trigger").contains("pg_get_triggerdef");
        assertThat(CatalogSql.TYPE).contains("pg_type").contains("pg_enum");
        assertThat(CatalogSql.PRIVILEGE).contains("relacl");
        assertThat(CatalogSql.COMMENT).contains("pg_description");

        assertThat(CatalogSql.DIMENSIONS).hasSize(10);
        assertThat(CatalogSql.sqlFor("TABLE")).isNotBlank();
    }

    @Test
    void systemSchemasAlwaysExcluded() {
        List<String> empty = List.of();
        assertThat(CatalogSql.isExcludedSchema("pg_catalog", empty)).isTrue();
        assertThat(CatalogSql.isExcludedSchema("information_schema", empty)).isTrue();
        assertThat(CatalogSql.isExcludedSchema("pg_toast", empty)).isTrue();
        assertThat(CatalogSql.isExcludedSchema("pg_temp_1", empty)).isTrue();
    }

    @Test
    void userSchemasKeptByDefault() {
        List<String> empty = List.of();
        assertThat(CatalogSql.isExcludedSchema("public", empty)).isFalse();
        assertThat(CatalogSql.isExcludedSchema("app_data", empty)).isFalse();
    }

    @Test
    void configuredExcludedSchemasApplied() {
        List<String> excluded = List.of("audit");
        assertThat(CatalogSql.isExcludedSchema("audit", excluded)).isTrue();
        assertThat(CatalogSql.isExcludedSchema("public", excluded)).isFalse();
    }
}

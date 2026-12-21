package com.vastbase.migrator.ddl;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ObjectSnapshotServiceTest {

    private final ObjectSnapshotService service = new ObjectSnapshotService();

    @Test
    void supportsPostgresFamilyButNotH2() throws SQLException {
        Connection pg = mock(Connection.class);
        DatabaseMetaData meta = mock(DatabaseMetaData.class);
        when(pg.getMetaData()).thenReturn(meta);
        when(meta.getDatabaseProductName()).thenReturn("PostgreSQL");
        assertThat(service.supportsSnapshot(pg)).isTrue();
        when(meta.getDatabaseProductName()).thenReturn("openGauss");
        assertThat(service.supportsSnapshot(pg)).isTrue();
        when(meta.getDatabaseProductName()).thenReturn("Vastbase");
        assertThat(service.supportsSnapshot(pg)).isTrue();
        when(meta.getDatabaseProductName()).thenReturn("H2");
        assertThat(service.supportsSnapshot(pg)).isFalse();
    }

    @Test
    void commentCaptureReusesTypedDefinition() throws SQLException {
        List<SnapshotStatement> stmts = service.capture(mock(Connection.class), "COMMENT", "public", "t1.c1",
                "COLUMN:备注");
        assertThat(stmts).hasSize(1);
        assertThat(stmts.get(0).stage()).isEqualTo("COMMENT");
        assertThat(stmts.get(0).sql()).isEqualTo("COMMENT ON COLUMN public.t1.c1 IS '备注'");
    }

    @Test
    void unknownDimensionThrows() throws SQLException {
        assertThatThrownBy(() -> service.capture(mock(Connection.class), "UNKNOWN", "public", "t1", null))
                .isInstanceOf(SQLException.class);
    }

    @Test
    void stageOrderAlignsWithCreateBatch() {
        assertThat(ObjectSnapshotService.stageRank("TYPE")).isLessThan(ObjectSnapshotService.stageRank("SEQUENCE"));
        assertThat(ObjectSnapshotService.stageRank("SEQUENCE")).isLessThan(ObjectSnapshotService.stageRank("TABLE"));
        assertThat(ObjectSnapshotService.stageRank("TABLE")).isLessThan(ObjectSnapshotService.stageRank("CONSTRAINT"));
        assertThat(ObjectSnapshotService.stageRank("TRIGGER")).isLessThan(ObjectSnapshotService.stageRank("PRIVILEGE"));
        assertThat(ObjectSnapshotService.stageRank("COMMENT")).isEqualTo(10);
    }
}

package com.vastbase.migrator.ddl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class DdlObjectSnapshotRepositoryTest {

    @Autowired
    private DdlObjectSnapshotRepository repository;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    @AfterEach
    void clean() {
        jdbc.update("DELETE FROM ddl_object_snapshot");
    }

    @Test
    void saveFindMarkAndDeleteSnapshot() {
        List<SnapshotStatement> statements = List.of(
                new SnapshotStatement("TABLE", 1, "CREATE TABLE public.t (id integer)"),
                new SnapshotStatement("COMMENT", 2, "COMMENT ON TABLE public.t IS '表'"));
        repository.saveAll(10L, List.of(new DdlObjectSnapshotRepository.CapturedSnapshot(
                20L, "TABLE", "public", "t", statements)));

        assertThat(repository.exists(10L, 20L)).isTrue();
        Optional<List<SnapshotStatement>> found = repository.findStatements(10L, 20L);
        assertThat(found).isPresent();
        assertThat(found.get()).isEqualTo(statements);

        repository.markRestore(10L, 20L, "RESTORE_FAILED", "permission denied");
        List<java.util.Map<String, Object>> rows = repository.listByTask(10L);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("RESTORE_STATUS")).isEqualTo("RESTORE_FAILED");

        repository.deleteByTask(10L);
        assertThat(repository.exists(10L, 20L)).isFalse();
    }
}

package com.vastbase.migrator.migrate;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RestoreLogParserTest {

    @Test
    void parsesVastbaseRestoreLogTableCompletion() {
        RestoreLogParser.Parsed parsed = RestoreLogParser.parseLines(List.of(
                "start restore operation ...",
                "object t1 start importing by pid 32774",
                "table t1 complete data imported !",
                "object t1_pkey start importing by pid 32774",
                "object t2 finish importing by pid 32775",
                "restore operation successful"));

        assertThat(parsed.tableStatuses()).containsEntry("t1", "DONE");
        assertThat(parsed.tableStatuses()).containsEntry("t2", "DONE");
        assertThat(parsed.errors()).isEmpty();
    }

    @Test
    void collectsErrorLinesAndUnknownTablesRemainAbsent() {
        RestoreLogParser.Parsed parsed = RestoreLogParser.parseLines(List.of(
                "ERROR: schema \"app\" does not exist",
                "could not execute query: ERROR: relation \"t9\" does not exist"));
        assertThat(parsed.errors()).hasSizeGreaterThanOrEqualTo(2);
        assertThat(parsed.tableStatuses()).doesNotContainKey("t1");
    }
}

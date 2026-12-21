package com.vastbase.migrator.report;

import com.vastbase.migrator.config.AppProperties;
import com.vastbase.migrator.infra.staging.StagingManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@ActiveProfiles("test")
class ReportGeneratorTest {

    @Autowired
    private ReportGenerator reportGenerator;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AppProperties props;

    @BeforeEach
    void cleanUp() throws IOException {
        jdbc.update("DELETE FROM report_file");
        Path reports = Paths.get(props.getReportsRoot());
        if (Files.exists(reports)) {
            try (Stream<Path> paths = Files.walk(reports)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
        Files.createDirectories(reports);
    }

    @Test
    void generatesSelfContainedHtmlWithTwoSections() throws IOException {
        List<ReportSection> sections = List.of(
                new ReportSection("表", "<table><tr><th>表名</th></tr><tr><td>t_user</td></tr></table>"),
                new ReportSection("索引", "<table><tr><th>索引名</th></tr><tr><td>idx_user</td></tr></table>"));

        ReportFile file = reportGenerator.generate("COMPARE", 1L, "对象比对报告", sections);

        assertThat(file.getId()).isNotNull();
        Path htmlPath = Path.of(file.getFilePath());
        assertThat(htmlPath).exists();
        String html = Files.readString(htmlPath);
        assertThat(html).contains("<title>对象比对报告</title>");
        assertThat(html).contains("<style>");
        assertThat(html).contains("t_user");
        assertThat(html).contains("idx_user");
        assertThat(html).doesNotContain("<link");
        assertThat(html).doesNotContain("<script src");
    }

    @Test
    void archivesFileAndRegistersReportFile() throws IOException {
        ReportSection section = new ReportSection("表", "<table><tr><td>x</td></tr></table>");
        ReportFile file = reportGenerator.generate("COMPARE", 2L, "标题", List.of(section));

        Path reportsRoot = Paths.get(props.getReportsRoot()).toAbsolutePath().normalize();
        Path htmlPath = Path.of(file.getFilePath()).toAbsolutePath().normalize();
        assertThat(htmlPath).exists();
        assertThat(htmlPath.getParent()).isEqualTo(reportsRoot);

        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM report_file WHERE task_id = 2", Integer.class);
        assertThat(count).isEqualTo(1);

        String storedPath = jdbc.queryForObject(
                "SELECT file_path FROM report_file WHERE task_id = 2", String.class);
        assertThat(Path.of(storedPath)).exists();
    }

    @Test
    void writeFailureLeavesNoArtifactAndNoRecord() throws IOException {
        // stagingRoot 指向一个已存在的文件，createDir 必然失败
        Path badRoot = Paths.get(props.getStagingRoot(), "not-a-dir-blocker");
        Files.createDirectories(badRoot.getParent());
        Files.writeString(badRoot, "blocker");

        StagingManager badStaging = new StagingManager(badRoot, Paths.get(props.getReportsRoot()));
        ReportGenerator failing = new ReportGenerator(badStaging, jdbc);

        ReportSection section = new ReportSection("表", "<table><tr><td>x</td></tr></table>");
        assertThatThrownBy(() -> failing.generate("COMPARE", 3L, "标题", List.of(section)))
                .isInstanceOf(IOException.class);

        Path reportsRoot = Paths.get(props.getReportsRoot());
        try (Stream<Path> files = Files.list(reportsRoot)) {
            assertThat(files.count()).isZero();
        }
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM report_file WHERE task_id = 3", Integer.class);
        assertThat(count).isZero();
    }
}

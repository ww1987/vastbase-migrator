package com.vastbase.migrator.report;

import com.vastbase.migrator.config.AppProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.stream.Stream;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReportControllerTest {

    @Autowired
    private MockMvc mvc;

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

    private long seedReport(String type, long taskId, String marker) throws IOException {
        ReportFile file = reportGenerator.generate(type, taskId, "报告-" + marker,
                List.of(new ReportSection("区块", "<table><tr><td>" + marker + "</td></tr></table>")));
        return file.getId();
    }

    @Test
    void listFiltersByTaskId() throws Exception {
        seedReport("COMPARE", 10L, "task10");
        seedReport("COMPARE", 11L, "task11");

        mvc.perform(get("/api/reports").param("taskId", "10"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(jsonPath("$.data.length()").value(1))
                    .andExpect(jsonPath("$.data[0].taskId").value(10))
                    .andExpect(jsonPath("$.data[0].fileName").isNotEmpty());

            mvc.perform(get("/api/reports"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.length()").value(2));
    }

    @Test
    void downloadReturnsHtmlFileStream() throws Exception {
        long id = seedReport("COMPARE", 12L, "download-marker");

        mvc.perform(get("/api/reports/" + id + "/download"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/html"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("download-marker")));
    }

    @Test
    void downloadUnknownIdReturnsBusinessError() throws Exception {
        mvc.perform(get("/api/reports/999999/download"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(5000))
                .andExpect(jsonPath("$.message").isNotEmpty());
    }
}

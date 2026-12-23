package com.vastbase.migrator.migrate;

import com.vastbase.migrator.common.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.io.InputStream;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MigrateControllerImportTest {

    private MockMvc mvc;
    private ExcelTableImportService excelService;

    @BeforeEach
    void setUp() {
        MigrateService migrateService = mock(MigrateService.class);
        excelService = mock(ExcelTableImportService.class);
        mvc = MockMvcBuilders.standaloneSetup(new MigrateController(migrateService, excelService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void importExcelReturnsMatchedAndIgnored() throws Exception {
        when(excelService.importFromStream(any(InputStream.class), eq(1L), eq("app")))
                .thenReturn(new ExcelTableImportService.ImportResult(List.of("t1"), List.of("x"), 2));
        MockMultipartFile file = new MockMultipartFile("file", "tables.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", new byte[]{1});

        mvc.perform(multipart("/api/migrate-tasks/import-excel").file(file)
                        .param("sourceConnId", "1").param("schemaName", "app"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.matched[0]").value("t1"))
                .andExpect(jsonPath("$.data.ignored[0]").value("x"))
                .andExpect(jsonPath("$.data.totalRows").value(2));
    }

    @Test
    void importExcelRejectsEmptyFile() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "tables.xlsx",
                "application/octet-stream", new byte[0]);

        mvc.perform(multipart("/api/migrate-tasks/import-excel").file(file)
                        .param("sourceConnId", "1").param("schemaName", "app"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(5000))
                .andExpect(jsonPath("$.message").value("请上传非空的 Excel 文件"));
    }
}

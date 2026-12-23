package com.vastbase.migrator.migrate;

import com.vastbase.migrator.common.BusinessException;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ExcelTableImportServiceTest {

    private static byte[] xlsx(Consumer<Workbook> customizer) throws Exception {
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            customizer.accept(wb);
            wb.write(out);
            return out.toByteArray();
        }
    }

    @Test
    void parseFirstColumnReadsFirstSheetFirstColumnWithoutSkippingHeader() throws Exception {
        byte[] bytes = xlsx(wb -> {
            Sheet first = wb.createSheet("first");
            Row r0 = first.createRow(0);
            r0.createCell(0).setCellValue("t_header");
            r0.createCell(1).setCellValue("ignored_column");
            Row r1 = first.createRow(1);
            r1.createCell(0).setCellValue("  t2  ");
            first.createRow(2);
            Row r3 = first.createRow(3);
            r3.createCell(0).setCellValue("t2");
            Row r4 = first.createRow(4);
            r4.createCell(0).setCellValue("t3");
            Sheet second = wb.createSheet("second");
            second.createRow(0).createCell(0).setCellValue("t_other_sheet");
        });

        List<String> names = ExcelTableImportService.parseFirstColumn(new ByteArrayInputStream(bytes));

        assertThat(names).containsExactly("t_header", "t2", "t3");
    }

    @Test
    void matchKeepsMatchedAndDiscardsUnmatchedAndDuplicates() {
        ExcelTableImportService.ImportResult result = ExcelTableImportService.match(
                List.of("t1", "missing", "t2", "T1"), List.of("t2", "t1", "t3"));

        assertThat(result.matched()).containsExactly("t1", "t2");
        assertThat(result.ignored()).containsExactly("missing", "T1");
        assertThat(result.totalRows()).isEqualTo(4);
    }

    @Test
    void parseFirstColumnRejectsCorruptedFileWithFriendlyMessage() {
        assertThatThrownBy(() -> ExcelTableImportService.parseFirstColumn(
                new ByteArrayInputStream(new byte[]{1, 2, 3})))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("Excel 文件解析失败");
    }

    @Test
    void importFromStreamRejectsBlankFirstColumn() throws Exception {
        byte[] bytes = xlsx(wb -> {
            Sheet sheet = wb.createSheet("first");
            sheet.createRow(0).createCell(0).setCellValue("   ");
        });
        ExcelTableImportService service = new ExcelTableImportService(null, null);

        assertThatThrownBy(() -> service.importFromStream(new ByteArrayInputStream(bytes), 1L, "app"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("第一列没有可用表名");
    }
}

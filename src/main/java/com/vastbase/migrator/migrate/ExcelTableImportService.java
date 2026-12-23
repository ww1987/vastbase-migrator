package com.vastbase.migrator.migrate;

import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.common.ResultCode;
import com.vastbase.migrator.connection.ConnectionService;
import com.vastbase.migrator.model.DbConnection;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 从 Excel 第一个 sheet 第一列读取表名（不跳过首行），与源库当前 schema 表清单匹配。
 */
@Service
public class ExcelTableImportService {

    private final ConnectionService connectionService;
    private final MigrationCatalog catalog;

    public ExcelTableImportService(ConnectionService connectionService, MigrationCatalog catalog) {
        this.connectionService = connectionService;
        this.catalog = catalog;
    }

    public record ImportResult(List<String> matched, List<String> ignored, int totalRows) {
    }

    public ImportResult importFromFile(Path file, long sourceConnId, String schemaName) {
        try (InputStream in = Files.newInputStream(file)) {
            return importFromStream(in, sourceConnId, schemaName);
        } catch (IOException e) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "读取 Excel 文件失败，请检查文件路径与权限后重试");
        }
    }

    public ImportResult importFromStream(InputStream in, long sourceConnId, String schemaName) {
        if (schemaName == null || schemaName.isBlank()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "schemaName 不能为空");
        }
        List<String> names = parseFirstColumn(in);
        if (names.isEmpty()) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "Excel 第一个 sheet 的第一列没有可用表名");
        }
        List<String> schemaTables = listSchemaTables(sourceConnId, schemaName.trim());
        return match(names, schemaTables);
    }

    static ImportResult match(List<String> names, List<String> schemaTables) {
        Set<String> existing = new LinkedHashSet<>(schemaTables);
        List<String> matched = new ArrayList<>();
        List<String> ignored = new ArrayList<>();
        for (String name : names) {
            if (existing.contains(name)) {
                matched.add(name);
            } else {
                ignored.add(name);
            }
        }
        return new ImportResult(matched, ignored, names.size());
    }

    static List<String> parseFirstColumn(InputStream in) {
        if (in == null) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR, "请上传非空的 Excel 文件");
        }
        try (Workbook workbook = WorkbookFactory.create(in)) {
            if (workbook.getNumberOfSheets() == 0) {
                throw new BusinessException(ResultCode.INTERNAL_ERROR, "Excel 文件中没有工作表");
            }
            Sheet sheet = workbook.getSheetAt(0);
            DataFormatter formatter = new DataFormatter();
            Set<String> names = new LinkedHashSet<>();
            for (Row row : sheet) {
                Cell cell = row.getCell(0);
                if (cell == null) {
                    continue;
                }
                String value = formatter.formatCellValue(cell);
                if (value == null) {
                    continue;
                }
                String trimmed = value.trim();
                if (!trimmed.isEmpty()) {
                    names.add(trimmed);
                }
            }
            return new ArrayList<>(names);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR,
                    "Excel 文件解析失败，请确认上传的是有效的 .xls 或 .xlsx 文件");
        }
    }

    private List<String> listSchemaTables(long sourceConnId, String schemaName) {
        DbConnection source = connectionService.get(sourceConnId);
        try (Connection sc = catalog.open(source)) {
            if (!catalog.schemaExists(sc, schemaName)) {
                throw new BusinessException(ResultCode.INTERNAL_ERROR, "源库 schema 不存在: " + schemaName);
            }
            return catalog.listTables(sc, schemaName);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(ResultCode.INTERNAL_ERROR,
                    "读取源库表清单失败，请检查源库连接、schema 及账号权限后重试");
        }
    }
}

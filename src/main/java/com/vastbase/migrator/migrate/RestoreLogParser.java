package com.vastbase.migrator.migrate;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * vb_restore 日志解析：提取表级导入状态。格式以 Vastbase G100 实测日志为准：
 *   table t1 complete data imported !
 *   object t1 start importing by pid 123
 *   object t1 finish importing by pid 123
 * 解析失败不阻塞任务，未识别的表由调用方置 UNKNOWN。
 */
public final class RestoreLogParser {

    private static final Pattern TABLE_DONE = Pattern.compile(
            "(?i)^\\s*table\\s+(\\S+)\\s+complete data imported");
    private static final Pattern OBJECT_DONE = Pattern.compile(
            "(?i)^\\s*object\\s+(\\S+)\\s+finish importing");
    private static final Pattern OBJECT_START = Pattern.compile(
            "(?i)^\\s*object\\s+(\\S+)\\s+start importing");
    private static final Pattern ERROR_LINE = Pattern.compile(
            "(?i)(ERROR:|could not execute query|failed|Error while PROCESSING TOC)");

    private RestoreLogParser() {
    }

    public static Parsed parse(Path logFile) throws IOException {
        Map<String, String> statuses = new LinkedHashMap<>();
        List<String> errors = new ArrayList<>();
        if (logFile == null || !Files.isRegularFile(logFile)) {
            return new Parsed(statuses, errors);
        }
        try (BufferedReader reader = Files.newBufferedReader(logFile, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                parseLine(line, statuses, errors);
            }
        }
        return new Parsed(statuses, errors);
    }

    public static Parsed parseLines(List<String> lines) {
        Map<String, String> statuses = new LinkedHashMap<>();
        List<String> errors = new ArrayList<>();
        if (lines != null) {
            for (String line : lines) {
                parseLine(line, statuses, errors);
            }
        }
        return new Parsed(statuses, errors);
    }

    private static void parseLine(String line, Map<String, String> statuses, List<String> errors) {
        Matcher done = TABLE_DONE.matcher(line);
        if (done.find()) {
            statuses.put(normalizeName(done.group(1)), "DONE");
            return;
        }
        Matcher objDone = OBJECT_DONE.matcher(line);
        if (objDone.find()) {
            String name = normalizeName(objDone.group(1));
            if (!name.toLowerCase(Locale.ROOT).endsWith("_pkey")) {
                statuses.putIfAbsent(name, "DONE");
            }
            return;
        }
        Matcher start = OBJECT_START.matcher(line);
        if (start.find()) {
            String name = normalizeName(start.group(1));
            statuses.putIfAbsent(name, "RUNNING");
            return;
        }
        if (ERROR_LINE.matcher(line).find()) {
            errors.add(line.trim());
        }
    }

    private static String normalizeName(String raw) {
        String name = raw.trim();
        if (name.startsWith("public.")) {
            name = name.substring("public.".length());
        }
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) {
            name = name.substring(dot + 1);
        }
        if (name.length() >= 2 && name.startsWith("\"") && name.endsWith("\"")) {
            name = name.substring(1, name.length() - 1);
        }
        return name;
    }

    public record Parsed(Map<String, String> tableStatuses, List<String> errors) {
    }
}

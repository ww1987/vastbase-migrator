package com.vastbase.migrator.migrate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 将 application.yml 中的命令模板渲染为 ProcessBuilder 参数列表（不经过 shell，避免注入）。
 * 支持 {name} 单值占位符（值作为单个参数，即使含空格），列表占位符展开为多个参数，空值占位符自动省略。
 */
public final class CommandTemplateRenderer {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([A-Za-z0-9_]+)}");

    private CommandTemplateRenderer() {
    }

    public static List<String> render(String template, Map<String, String> vars,
                                      Map<String, List<String>> listVars) {
        if (template == null || template.isBlank()) {
            throw new IllegalArgumentException("命令模板不能为空");
        }
        List<String> tokens = tokenize(template);
        List<String> result = new ArrayList<>();
        for (String token : tokens) {
            Matcher exact = PLACEHOLDER.matcher(token);
            if (exact.matches() && listVars != null && listVars.containsKey(exact.group(1))) {
                List<String> list = listVars.get(exact.group(1));
                if (list != null) {
                    result.addAll(list);
                }
                continue;
            }
            if (exact.matches()) {
                String key = exact.group(1);
                String value = vars == null ? null : vars.get(key);
                if (value == null || value.isBlank()) {
                    continue;
                }
                result.add(value);
                continue;
            }
            Matcher m = PLACEHOLDER.matcher(token);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String value = vars == null ? null : vars.get(m.group(1));
                if (value == null) {
                    value = "";
                }
                m.appendReplacement(sb, Matcher.quoteReplacement(value));
            }
            m.appendTail(sb);
            String expanded = sb.toString();
            if (!expanded.isEmpty()) {
                result.add(expanded);
            }
        }
        return result;
    }

    /** 空白分词，支持单引号/双引号包裹含空格的参数 */
    static List<String> tokenize(String template) {
        List<String> tokens = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inSingle = false;
        boolean inDouble = false;
        boolean hasToken = false;
        for (int i = 0; i < template.length(); i++) {
            char ch = template.charAt(i);
            if (ch == '\'' && !inDouble) {
                inSingle = !inSingle;
                hasToken = true;
            } else if (ch == '"' && !inSingle) {
                inDouble = !inDouble;
                hasToken = true;
            } else if (Character.isWhitespace(ch) && !inSingle && !inDouble) {
                if (hasToken || cur.length() > 0) {
                    tokens.add(cur.toString());
                    cur.setLength(0);
                    hasToken = false;
                }
            } else {
                cur.append(ch);
                hasToken = true;
            }
        }
        if (hasToken || cur.length() > 0) {
            tokens.add(cur.toString());
        }
        return tokens;
    }
}

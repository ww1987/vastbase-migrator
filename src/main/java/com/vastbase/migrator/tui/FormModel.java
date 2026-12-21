package com.vastbase.migrator.tui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 表单数据模型与校验（纯逻辑，可单测）。 */
public class FormModel {

    private final List<FormField> fields = new ArrayList<>();

    public FormModel add(FormField field) {
        fields.add(field);
        return this;
    }

    public List<FormField> fields() {
        return fields;
    }

    public FormField field(String key) {
        for (FormField f : fields) {
            if (f.key.equals(key)) {
                return f;
            }
        }
        throw new IllegalArgumentException("未知字段: " + key);
    }

    public String value(String key) {
        return field(key).value;
    }

    public void set(String key, String value) {
        field(key).value = value == null ? "" : value;
    }

    public Integer getInt(String key) {
        String v = value(key);
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public Double getDouble(String key) {
        String v = value(key);
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return Double.parseDouble(v.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public boolean getBool(String key) {
        return "true".equalsIgnoreCase(value(key));
    }

    public Map<String, String> values() {
        Map<String, String> m = new LinkedHashMap<>();
        for (FormField f : fields) {
            m.put(f.key, f.value);
        }
        return m;
    }

    /** 校验全部字段，返回中文错误提示；通过返回 null。 */
    public String validate() {
        for (FormField f : fields) {
            String v = f.value == null ? "" : f.value.trim();
            if (f.required && v.isEmpty()) {
                return f.label + "不能为空";
            }
            if (f.kind == FormField.Kind.INT && !v.isEmpty()) {
                int n;
                try {
                    n = Integer.parseInt(v);
                } catch (NumberFormatException e) {
                    return f.label + "必须是整数";
                }
                if (f.minInt != null && n < f.minInt || f.maxInt != null && n > f.maxInt) {
                    return f.label + "必须在 " + f.minInt + "~" + f.maxInt + " 之间";
                }
            }
            if (f.kind == FormField.Kind.DOUBLE && !v.isEmpty()) {
                double n;
                try {
                    n = Double.parseDouble(v);
                } catch (NumberFormatException e) {
                    return f.label + "必须是数字";
                }
                if (Double.isNaN(n) || f.minDouble != null && n < f.minDouble
                        || f.maxDouble != null && n > f.maxDouble) {
                    return f.label + "必须在 " + f.minDouble + "~" + f.maxDouble + " 之间";
                }
            }
        }
        return null;
    }
}

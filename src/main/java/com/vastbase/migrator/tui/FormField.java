package com.vastbase.migrator.tui;

import java.util.ArrayList;
import java.util.List;

/** 表单项定义。 */
public class FormField {

    public enum Kind { TEXT, PASSWORD, SELECT, INT, DOUBLE, BOOL, TEXTAREA }

    public record Choice(String value, String label) {
    }

    public final String key;
    public final String label;
    public final Kind kind;
    public String value;
    public boolean required;
    public final List<Choice> choices = new ArrayList<>();
    public Integer minInt;
    public Integer maxInt;
    public Double minDouble;
    public Double maxDouble;
    public boolean readOnly;

    private FormField(String key, String label, Kind kind, String value) {
        this.key = key;
        this.label = label;
        this.kind = kind;
        this.value = value == null ? "" : value;
    }

    public static FormField text(String key, String label, String initial) {
        return new FormField(key, label, Kind.TEXT, initial);
    }

    public static FormField password(String key, String label) {
        return new FormField(key, label, Kind.PASSWORD, "");
    }

    public static FormField select(String key, String label, List<Choice> choices, String initial) {
        FormField f = new FormField(key, label, Kind.SELECT, initial);
        f.choices.addAll(choices);
        if ((f.value == null || f.value.isEmpty()) && !choices.isEmpty()) {
            f.value = choices.get(0).value();
        }
        return f;
    }

    public static FormField intField(String key, String label, String initial, Integer min, Integer max) {
        FormField f = new FormField(key, label, Kind.INT, initial);
        f.minInt = min;
        f.maxInt = max;
        return f;
    }

    public static FormField doubleField(String key, String label, String initial, Double min, Double max) {
        FormField f = new FormField(key, label, Kind.DOUBLE, initial);
        f.minDouble = min;
        f.maxDouble = max;
        return f;
    }

    public static FormField bool(String key, String label, boolean initial) {
        return new FormField(key, label, Kind.BOOL, String.valueOf(initial));
    }

    public static FormField textarea(String key, String label, String initial) {
        return new FormField(key, label, Kind.TEXTAREA, initial);
    }

    public FormField required() {
        this.required = true;
        return this;
    }

    public FormField readOnly() {
        this.readOnly = true;
        return this;
    }

    public String selectedLabel() {
        for (Choice c : choices) {
            if (c.value().equals(value)) {
                return c.label();
            }
        }
        return value == null ? "" : value;
    }
}

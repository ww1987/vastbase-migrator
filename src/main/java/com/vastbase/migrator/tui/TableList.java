package com.vastbase.migrator.tui;

import java.util.ArrayList;
import java.util.List;

/** 可滚动表格：行由调用方预先格式化为字符串列表。 */
public class TableList {

    private final List<String> headers;
    private final int[] widths;
    private final List<List<String>> rows = new ArrayList<>();
    private int selected = 0;
    private int offset = 0;

    public TableList(List<String> headers, int... widths) {
        this.headers = headers;
        this.widths = widths.clone();
    }

    public void setRows(List<List<String>> newRows) {
        rows.clear();
        rows.addAll(newRows);
        if (selected >= rows.size()) {
            selected = Math.max(0, rows.size() - 1);
        }
    }

    public void resetRows(List<List<String>> newRows) {
        rows.clear();
        rows.addAll(newRows);
        selected = 0;
        offset = 0;
    }

    public int size() {
        return rows.size();
    }

    public int selectedIndex() {
        return selected;
    }

    public List<String> selected() {
        return rows.isEmpty() ? null : rows.get(selected);
    }

    public boolean isEmpty() {
        return rows.isEmpty();
    }

    /** 仅处理导航键；返回是否消费。 */
    public boolean handleKey(Key key) {
        if (rows.isEmpty()) {
            return false;
        }
        if (key.is(Key.Kind.UP)) {
            move(-1);
            return true;
        }
        if (key.is(Key.Kind.DOWN)) {
            move(1);
            return true;
        }
        if (key.is(Key.Kind.PAGE_UP)) {
            move(-10);
            return true;
        }
        if (key.is(Key.Kind.PAGE_DOWN)) {
            move(10);
            return true;
        }
        if (key.is(Key.Kind.HOME)) {
            selected = 0;
            return true;
        }
        if (key.is(Key.Kind.END)) {
            selected = rows.size() - 1;
            return true;
        }
        return false;
    }

    private void move(int delta) {
        int next = selected + delta;
        if (next < 0) {
            next = 0;
        }
        if (next >= rows.size()) {
            next = rows.size() - 1;
        }
        selected = next;
    }

    public String rowText(List<String> cells) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < widths.length; i++) {
            String cell = i < cells.size() ? cells.get(i) : "";
            sb.append(Ui.fit(cell, widths[i]));
        }
        return sb.toString();
    }

    /** 渲染表头与数据行，最多占用 maxRows 行（含表头）。返回渲染的行数。 */
    public int render(Frame frame, int maxRows, String emptyText) {
        if (maxRows <= 0) {
            return 0;
        }
        frame.addBold(" " + rowText(headers));
        int rendered = 1;
        if (rows.isEmpty()) {
            if (rendered < maxRows) {
                frame.add(" " + emptyText);
                rendered++;
            }
            return rendered;
        }
        int visible = Math.max(1, maxRows - 1);
        if (selected < offset) {
            offset = selected;
        }
        if (selected >= offset + visible) {
            offset = selected - visible + 1;
        }
        if (offset < 0) {
            offset = 0;
        }
        for (int i = offset; i < rows.size() && rendered < maxRows; i++) {
            String line = " " + rowText(rows.get(i));
            if (i == selected) {
                frame.addReverse(line);
            } else {
                frame.add(line);
            }
            rendered++;
        }
        return rendered;
    }
}

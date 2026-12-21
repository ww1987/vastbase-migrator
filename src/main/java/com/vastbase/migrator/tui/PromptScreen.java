package com.vastbase.migrator.tui;

import java.util.function.Consumer;

/** 单行输入提示屏（搜索、导出路径等）。 */
public class PromptScreen extends Screen {

    private final String screenTitle;
    private final String label;
    private String value;
    private final Consumer<String> onConfirm;
    private int cursor;

    public PromptScreen(String title, String label, String initial, Consumer<String> onConfirm) {
        this.screenTitle = title;
        this.label = label;
        this.value = initial == null ? "" : initial;
        this.cursor = this.value.length();
        this.onConfirm = onConfirm;
    }

    @Override
    public String title() {
        return screenTitle;
    }

    @Override
    public String help() {
        return "Enter 确认  Esc 取消";
    }

    @Override
    public void onKey(Key key) {
        switch (key.kind()) {
            case ESC -> app.pop();
            case ENTER -> {
                String v = value;
                app.pop();
                onConfirm.accept(v);
            }
            case BACKSPACE -> {
                if (cursor > 0) {
                    value = value.substring(0, cursor - 1) + value.substring(cursor);
                    cursor--;
                }
            }
            case DELETE -> {
                if (cursor < value.length()) {
                    value = value.substring(0, cursor) + value.substring(cursor + 1);
                }
            }
            case LEFT -> cursor = Math.max(0, cursor - 1);
            case RIGHT -> cursor = Math.min(value.length(), cursor + 1);
            case HOME -> cursor = 0;
            case END -> cursor = value.length();
            case CHAR -> {
                if (!Character.isISOControl(key.ch())) {
                    value = value.substring(0, cursor) + key.ch() + value.substring(cursor);
                    cursor++;
                }
            }
            default -> {
            }
        }
    }

    @Override
    public void render(Frame frame) {
        frame.add(" " + label);
        frame.addBlank();
        int shownWidth = Math.max(10, frame.width() - 8);
        String visible = value;
        int cur = cursor;
        if (Ui.width(visible) > shownWidth) {
            int start = Math.max(0, visible.length() - shownWidth + cur);
            int end = Math.min(visible.length(), Math.max(cursor, start + shownWidth));
            visible = visible.substring(start, end);
            cur = cursor - start;
        }
        String withCursor = visible.substring(0, Math.min(cur, visible.length())) + "▏"
                + visible.substring(Math.min(cur, visible.length()));
        frame.add(" " + withCursor);
    }
}

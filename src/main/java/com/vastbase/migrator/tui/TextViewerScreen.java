package com.vastbase.migrator.tui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 只读滚动文本查看器。 */
public class TextViewerScreen extends Screen {

    private final String screenTitle;
    private final String content;
    private final Map<Character, String> actionLabels = new LinkedHashMap<>();
    private final Map<Character, Runnable> actions = new LinkedHashMap<>();
    private int scroll = 0;
    private int lastVisible = 10;
    private int lastMaxScroll = 0;

    public TextViewerScreen(String title, String content) {
        this.screenTitle = title;
        this.content = content == null ? "" : content;
    }

    public TextViewerScreen action(char key, String label, Runnable action) {
        actionLabels.put(Character.toLowerCase(key), label);
        actions.put(Character.toLowerCase(key), action);
        return this;
    }

    @Override
    public String title() {
        return screenTitle;
    }

    @Override
    public String help() {
        StringBuilder sb = new StringBuilder("↑↓ PgUp PgDn 滚动");
        for (Map.Entry<Character, String> e : actionLabels.entrySet()) {
            sb.append("  ").append(Character.toUpperCase(e.getKey())).append(" ").append(e.getValue());
        }
        sb.append("  Esc 返回");
        return sb.toString();
    }

    @Override
    public void onKey(Key key) {
        if (key.is(Key.Kind.ESC)) {
            app.pop();
            return;
        }
        if (key.is(Key.Kind.UP)) {
            scroll--;
        } else if (key.is(Key.Kind.DOWN)) {
            scroll++;
        } else if (key.is(Key.Kind.PAGE_UP)) {
            scroll -= Math.max(1, lastVisible - 2);
        } else if (key.is(Key.Kind.PAGE_DOWN)) {
            scroll += Math.max(1, lastVisible - 2);
        } else if (key.is(Key.Kind.HOME)) {
            scroll = 0;
        } else if (key.is(Key.Kind.END)) {
            scroll = lastMaxScroll;
        } else if (key.kind() == Key.Kind.CHAR) {
            Runnable r = actions.get(Character.toLowerCase(key.ch()));
            if (r != null) {
                r.run();
                return;
            }
        }
        scroll = Math.max(0, Math.min(scroll, lastMaxScroll));
    }

    @Override
    public void render(Frame frame) {
        int textRows = Math.max(1, frame.height() - 1);
        List<String> visual = Ui.wrapLines(content, Math.max(10, frame.width() - 3));
        if (visual.isEmpty()) {
            visual = new ArrayList<>(List.of("（无内容）"));
        }
        lastVisible = textRows;
        lastMaxScroll = Math.max(0, visual.size() - textRows);
        if (scroll > lastMaxScroll) {
            scroll = lastMaxScroll;
        }
        if (scroll < 0) {
            scroll = 0;
        }
        int shown = 0;
        for (int i = scroll; i < visual.size() && shown < textRows; i++, shown++) {
            frame.add(" " + visual.get(i));
        }
        while (shown < textRows) {
            frame.add("");
            shown++;
        }
        int end = Math.min(visual.size(), scroll + textRows);
        frame.add(" -- 第 " + (scroll + 1) + "-" + end + " 行 / 共 " + visual.size() + " 行 --");
    }
}

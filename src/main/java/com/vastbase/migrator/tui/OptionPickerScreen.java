package com.vastbase.migrator.tui;

import java.util.List;
import java.util.function.Consumer;

/** 单选列表屏。 */
public class OptionPickerScreen extends Screen {

    private final String screenTitle;
    private final List<String> labels;
    private final Consumer<String> onPick;
    private int selected;

    public OptionPickerScreen(String title, List<String> labels, int selectedIndex, Consumer<String> onPick) {
        this.screenTitle = title;
        this.labels = List.copyOf(labels);
        this.onPick = onPick;
        this.selected = Math.max(0, Math.min(selectedIndex, Math.max(0, labels.size() - 1)));
    }

    @Override
    public String title() {
        return screenTitle;
    }

    @Override
    public String help() {
        return "↑↓ 选择  Enter 确认  Esc 取消";
    }

    @Override
    public void onKey(Key key) {
        if (key.is(Key.Kind.ESC)) {
            app.pop();
            return;
        }
        if (labels.isEmpty()) {
            return;
        }
        if (key.is(Key.Kind.UP)) {
            selected = (selected - 1 + labels.size()) % labels.size();
        } else if (key.is(Key.Kind.DOWN)) {
            selected = (selected + 1) % labels.size();
        } else if (key.is(Key.Kind.HOME)) {
            selected = 0;
        } else if (key.is(Key.Kind.END)) {
            selected = labels.size() - 1;
        } else if (key.is(Key.Kind.ENTER)) {
            String picked = labels.get(selected);
            app.pop();
            onPick.accept(picked);
        }
    }

    @Override
    public void render(Frame frame) {
        if (labels.isEmpty()) {
            frame.add("  （无可选项）");
            return;
        }
        for (int i = 0; i < labels.size() && frame.remaining() > 0; i++) {
            String line = " " + (i == selected ? "▸ " : "  ") + Ui.sanitize(labels.get(i));
            if (i == selected) {
                frame.addReverse(line);
            } else {
                frame.add(line);
            }
        }
    }
}

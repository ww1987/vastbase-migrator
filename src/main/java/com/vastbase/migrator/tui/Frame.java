package com.vastbase.migrator.tui;

import java.util.ArrayList;
import java.util.List;

/** 固定尺寸帧缓冲：每行已按终端显示宽度对齐。 */
public class Frame {

    private final int width;
    private final int height;
    private final List<String> lines = new ArrayList<>();

    public Frame(int width, int height) {
        this.width = width;
        this.height = Math.max(0, height);
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int remaining() {
        return Math.max(0, height - lines.size());
    }

    public List<String> lines() {
        return lines;
    }

    public void add(String text) {
        if (lines.size() >= height) {
            return;
        }
        lines.add(Ui.fit(text, width));
    }

    public void addBlank() {
        add("");
    }

    public void addBold(String text) {
        if (lines.size() >= height) {
            return;
        }
        lines.add("\u001b[1m" + Ui.fit(text, width) + "\u001b[0m");
    }

    public void addReverse(String text) {
        if (lines.size() >= height) {
            return;
        }
        lines.add("\u001b[7m" + Ui.fit(text, width) + "\u001b[0m");
    }

    public void addColor(String text, int colorCode) {
        if (lines.size() >= height) {
            return;
        }
        lines.add("\u001b[" + colorCode + "m" + Ui.fit(text, width) + "\u001b[0m");
    }

    public void fillBlank() {
        while (lines.size() < height) {
            lines.add(Ui.fit("", width));
        }
    }
}

package com.vastbase.migrator.tui;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** 多行文本编辑屏（DDL 人工替换、表单多行字段）。 */
public class TextEditScreen extends Screen {

    public interface Handler {
        void submit(String text, Consumer<String> errorSink);
    }

    private final String screenTitle;
    private final List<StringBuilder> lines = new ArrayList<>();
    private final Handler handler;
    private int row = 0;
    private int col = 0;
    private int top = 0;
    private String error;

    public TextEditScreen(String title, String initial, Handler handler) {
        this.screenTitle = title;
        this.handler = handler;
        String norm = initial == null ? "" : initial.replace("\r\n", "\n").replace("\r", "\n");
        for (String l : norm.split("\n", -1)) {
            lines.add(new StringBuilder(l));
        }
        if (lines.isEmpty()) {
            lines.add(new StringBuilder());
        }
        row = lines.size() - 1;
        col = lines.get(row).length();
    }

    @Override
    public String title() {
        return screenTitle;
    }

    @Override
    public String help() {
        return "Enter 换行  Ctrl+S 保存  Esc 取消  方向键移动";
    }

    @Override
    public void onKey(Key key) {
        StringBuilder line = lines.get(row);
        switch (key.kind()) {
            case ESC -> {
                app.pop();
                return;
            }
            case CTRL_S -> {
                handler.submit(String.join("\n", lines.stream().map(StringBuilder::toString).toList()), msg -> {
                    this.error = msg;
                    app.markDirty();
                });
                return;
            }
            case ENTER -> {
                String rest = line.substring(col);
                line.setLength(col);
                lines.add(row + 1, new StringBuilder(rest));
                row++;
                col = 0;
            }
            case BACKSPACE -> {
                if (col > 0) {
                    line.deleteCharAt(col - 1);
                    col--;
                } else if (row > 0) {
                    StringBuilder prev = lines.get(row - 1);
                    col = prev.length();
                    prev.append(line);
                    lines.remove(row);
                    row--;
                }
            }
            case DELETE -> {
                if (col < line.length()) {
                    line.deleteCharAt(col);
                } else if (row + 1 < lines.size()) {
                    line.append(lines.get(row + 1));
                    lines.remove(row + 1);
                }
            }
            case LEFT -> {
                if (col > 0) {
                    col--;
                } else if (row > 0) {
                    row--;
                    col = lines.get(row).length();
                }
            }
            case RIGHT -> {
                if (col < line.length()) {
                    col++;
                } else if (row + 1 < lines.size()) {
                    row++;
                    col = 0;
                }
            }
            case UP -> {
                if (row > 0) {
                    row--;
                    col = Math.min(col, lines.get(row).length());
                }
            }
            case DOWN -> {
                if (row + 1 < lines.size()) {
                    row++;
                    col = Math.min(col, lines.get(row).length());
                }
            }
            case HOME -> col = 0;
            case END -> col = line.length();
            case CHAR -> {
                if (!Character.isISOControl(key.ch())) {
                    line.insert(col, key.ch());
                    col++;
                }
            }
            default -> {
            }
        }
        error = null;
    }

    @Override
    public void render(Frame frame) {
        int footerRows = error == null || error.isBlank() ? 1 : 2;
        int viewRows = Math.max(1, frame.height() - footerRows);
        if (row < top) {
            top = row;
        }
        if (row >= top + viewRows) {
            top = row - viewRows + 1;
        }
        if (top < 0) {
            top = 0;
        }
        int textWidth = Math.max(10, frame.width() - 8);
        int shownRows = 0;
        for (int i = top; i < lines.size() && shownRows < viewRows; i++, shownRows++) {
            String raw = Ui.sanitize(lines.get(i).toString());
            String prefix = String.format(" %3d| ", i + 1);
            if (i == row) {
                int c = Math.min(col, raw.length());
                // 水平窗口：保证光标可见，左侧超出时以 … 提示
                int start = 0;
                int w = 0;
                for (int k = c - 1; k >= 0; k--) {
                    int cw = Math.max(1, Ui.width(String.valueOf(raw.charAt(k))));
                    if (w + cw > Math.max(1, textWidth - 1)) {
                        start = k + 1;
                        break;
                    }
                    w += cw;
                }
                String lead = start > 0 ? "…" : "";
                String shown = Ui.truncate(raw.substring(start, c), Math.max(0, textWidth - Ui.width(lead) - 1));
                String rest = Ui.truncate(raw.substring(c),
                        Math.max(0, textWidth - Ui.width(lead) - Ui.width(shown) - 1));
                frame.addReverse(prefix + lead + shown + "▏" + rest);
            } else {
                frame.add(prefix + raw);
            }
        }
        while (shownRows < viewRows) {
            frame.add("");
            shownRows++;
        }
        if (error != null && !error.isBlank()) {
            frame.addColor(" 错误: " + error, 31);
        }
        frame.add(" 行 " + (row + 1) + "/" + lines.size() + "  列 " + (col + 1));
    }
}

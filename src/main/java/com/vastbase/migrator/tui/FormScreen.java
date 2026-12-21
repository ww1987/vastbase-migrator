package com.vastbase.migrator.tui;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 通用表单屏幕。 */
public class FormScreen extends Screen {

    public interface Handler {
        void submit(FormModel model, Consumer<String> errorSink);
    }

    private final String screenTitle;
    private final FormModel model;
    private final Handler handler;
    private final Map<Character, ExtraAction> extras = new LinkedHashMap<>();

    private int focus = 0;
    private boolean editing = false;
    private int cursor = 0;
    private String editOriginal = "";
    private String error;
    private String info;
    private String intro;

    public FormScreen(String title, FormModel model, Handler handler) {
        this.screenTitle = title;
        this.model = model;
        this.handler = handler;
    }

    public FormScreen intro(String intro) {
        this.intro = intro;
        return this;
    }

    public FormScreen extra(char key, String label, Consumer<FormModel> action) {
        extras.put(Character.toLowerCase(key), new ExtraAction(label, action));
        return this;
    }

    public FormModel model() {
        return model;
    }

    public void setError(String error) {
        this.error = error;
        if (app != null) {
            app.markDirty();
        }
    }

    public void setInfo(String info) {
        this.info = info;
        this.error = null;
        if (app != null) {
            app.markDirty();
        }
    }

    private record ExtraAction(String label, Consumer<FormModel> action) {
    }

    @Override
    public String title() {
        return screenTitle;
    }

    @Override
    public String help() {
        StringBuilder sb = new StringBuilder("↑↓ 字段  Enter 编辑/选择  Ctrl+S 提交  Esc 取消");
        for (Map.Entry<Character, ExtraAction> e : extras.entrySet()) {
            sb.append("  ").append(Character.toUpperCase(e.getKey())).append(" ").append(e.getValue().label());
        }
        return sb.toString();
    }

    @Override
    public void onKey(Key key) {
        List<FormField> fields = model.fields();
        FormField current = fields.get(focus);
        if (key.is(Key.Kind.ESC)) {
            if (editing) {
                current.value = editOriginal;
                editing = false;
            } else {
                app.pop();
            }
            return;
        }
        if (key.is(Key.Kind.CTRL_S)) {
            commitEdit();
            submit();
            return;
        }
        if (editing) {
            handleEditKey(key, current);
            return;
        }
        if (key.is(Key.Kind.UP)) {
            focus = (focus - 1 + fields.size()) % fields.size();
            return;
        }
        if (key.is(Key.Kind.DOWN) || key.is(Key.Kind.TAB)) {
            focus = (focus + 1) % fields.size();
            return;
        }
        if (key.is(Key.Kind.ENTER)) {
            activate(current);
            return;
        }
        if (current.kind == FormField.Kind.BOOL && key.isChar(' ')) {
            current.value = String.valueOf(!"true".equalsIgnoreCase(current.value));
            return;
        }
        if (key.kind() == Key.Kind.CHAR) {
            char lower = Character.toLowerCase(key.ch());
            ExtraAction extra = extras.get(lower);
            if (extra != null) {
                error = null;
                extra.action().accept(model);
                return;
            }
        }
    }

    private void activate(FormField current) {
        if (current.readOnly) {
            return;
        }
        switch (current.kind) {
            case TEXT, PASSWORD, INT, DOUBLE -> startEdit(current);
            case BOOL -> current.value = String.valueOf(!"true".equalsIgnoreCase(current.value));
            case SELECT -> openSelect(current);
            case TEXTAREA -> openTextArea(current);
            default -> {
            }
        }
    }

    private void startEdit(FormField field) {
        editing = true;
        editOriginal = field.value;
        cursor = field.value == null ? 0 : field.value.length();
    }

    private void handleEditKey(Key key, FormField field) {
        String v = field.value == null ? "" : field.value;
        switch (key.kind()) {
            case ENTER, TAB -> {
                field.value = v;
                editing = false;
                focus = (focus + 1) % model.fields().size();
            }
            case BACKSPACE -> {
                if (cursor > 0) {
                    field.value = v.substring(0, cursor - 1) + v.substring(cursor);
                    cursor--;
                }
            }
            case DELETE -> {
                if (cursor < v.length()) {
                    field.value = v.substring(0, cursor) + v.substring(cursor + 1);
                }
            }
            case LEFT -> cursor = Math.max(0, cursor - 1);
            case RIGHT -> cursor = Math.min(v.length(), cursor + 1);
            case HOME -> cursor = 0;
            case END -> cursor = v.length();
            case CHAR -> {
                if (!Character.isISOControl(key.ch())) {
                    field.value = v.substring(0, cursor) + key.ch() + v.substring(cursor);
                    cursor++;
                }
            }
            default -> {
            }
        }
    }

    private void commitEdit() {
        if (editing) {
            editing = false;
        }
    }

    private void openSelect(FormField field) {
        List<String> labels = field.choices.stream().map(FormField.Choice::label).toList();
        String currentLabel = field.selectedLabel();
        app.push(new OptionPickerScreen(field.label, labels, labels.indexOf(currentLabel), label -> {
            for (FormField.Choice c : field.choices) {
                if (c.label().equals(label)) {
                    field.value = c.value();
                    break;
                }
            }
        }));
    }

    private void openTextArea(FormField field) {
        app.push(new TextEditScreen(field.label + "（Ctrl+S 确认，Esc 取消）", field.value,
                (text, errorSink) -> {
                    field.value = text;
                    app.pop();
                }));
    }

    /** 提交入口：子类可覆写以提供自定义提交逻辑。 */
    protected void onSubmit(FormModel formModel, Consumer<String> errorSink) {
        if (handler != null) {
            handler.submit(formModel, errorSink);
        }
    }

    private void submit() {
        error = model.validate();
        if (error != null) {
            return;
        }
        onSubmit(model, msg -> {
            this.error = msg;
            if (app != null) {
                app.markDirty();
            }
        });
    }

    @Override
    public void render(Frame frame) {
        if (intro != null && !intro.isBlank()) {
            for (String line : Ui.wrapLines(intro, frame.width() - 2)) {
                frame.add(" " + line);
            }
            frame.addBlank();
        }
        int labelWidth = 0;
        for (FormField f : model.fields()) {
            labelWidth = Math.max(labelWidth, Ui.width(f.label));
        }
        for (int i = 0; i < model.fields().size(); i++) {
            FormField f = model.fields().get(i);
            boolean focused = i == focus;
            String prefix = focused ? "▸ " : "  ";
            String label = Ui.padRight(f.label, labelWidth);
            String body;
            if (focused && editing) {
                String shown = f.kind == FormField.Kind.PASSWORD ? "*".repeat(f.value.length()) : f.value;
                int cur = Math.min(cursor, shown.length());
                body = "[ " + shown.substring(0, cur) + "▏" + shown.substring(cur) + " ]";
            } else {
                body = switch (f.kind) {
                    case PASSWORD -> f.value.isEmpty() ? "(未设置)" : "*".repeat(f.value.length());
                    case BOOL -> "true".equalsIgnoreCase(f.value) ? "[x] 是" : "[ ] 否";
                    case SELECT -> "◂ " + f.selectedLabel() + " ▸";
                    case TEXTAREA -> {
                        String oneLine = Ui.sanitize(f.value);
                        yield oneLine.isEmpty() ? "(空，Enter 编辑)" : Ui.truncate(oneLine, 60) + "（Enter 编辑）";
                    }
                    default -> f.value.isEmpty() ? "(空)" : f.value;
                };
                if (focused) {
                    body = "< " + body + " >";
                }
            }
            String line = " " + prefix + label + " : " + body;
            if (focused) {
                frame.addBold(line);
            } else {
                frame.add(line);
            }
        }
        if (info != null && !info.isBlank()) {
            frame.addBlank();
            for (String line : Ui.wrapLines(info, frame.width() - 4)) {
                frame.addColor(" " + line, 32);
            }
        }
        if (error != null && !error.isBlank()) {
            frame.addBlank();
            for (String line : Ui.wrapLines("错误: " + error, frame.width() - 4)) {
                frame.addColor(" " + line, 31);
            }
        }
    }
}

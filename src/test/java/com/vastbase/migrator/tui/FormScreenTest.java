package com.vastbase.migrator.tui;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class FormScreenTest {

    @Test
    void validateRequiredText() {
        FormModel m = new FormModel().add(FormField.text("name", "名称", "").required());
        assertThat(m.validate()).isEqualTo("名称不能为空");
        m.set("name", "  ");
        assertThat(m.validate()).isEqualTo("名称不能为空");
        m.set("name", "src");
        assertThat(m.validate()).isNull();
    }

    @Test
    void validateIntegerRangeAndSyntax() {
        FormModel m = new FormModel().add(FormField.intField("port", "端口", "abc", 1, 65535));
        assertThat(m.validate()).isEqualTo("端口必须是整数");
        m.set("port", "0");
        assertThat(m.validate()).isEqualTo("端口必须在 1~65535 之间");
        m.set("port", "70000");
        assertThat(m.validate()).isEqualTo("端口必须在 1~65535 之间");
        m.set("port", "5432");
        assertThat(m.validate()).isNull();
        assertThat(m.getInt("port")).isEqualTo(5432);
    }

    @Test
    void validateDoubleRange() {
        FormModel m = new FormModel().add(FormField.doubleField("ratio", "抽样比例", "0.1", 0.01, 1.0));
        assertThat(m.validate()).isNull();
        assertThat(m.getDouble("ratio")).isEqualTo(0.1);
        m.set("ratio", "0.001");
        assertThat(m.validate()).isEqualTo("抽样比例必须在 0.01~1.0 之间");
        m.set("ratio", "x");
        assertThat(m.validate()).isEqualTo("抽样比例必须是数字");
        m.set("ratio", "1");
        assertThat(m.validate()).isNull();
    }

    @Test
    void boolAndSelectValues() {
        FormModel m = new FormModel()
                .add(FormField.bool("clean", "覆盖模式", true))
                .add(FormField.select("role", "角色", List.of(
                        new FormField.Choice("SOURCE", "源库"),
                        new FormField.Choice("TARGET", "目标库")), null));
        assertThat(m.getBool("clean")).isTrue();
        assertThat(m.value("role")).isEqualTo("SOURCE");
        m.set("clean", "false");
        assertThat(m.getBool("clean")).isFalse();
        assertThat(m.field("role").selectedLabel()).isEqualTo("源库");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> m.value("missing"));
    }

    @Test
    void rejectedFailuresAndUnknownKeys() {
        FormModel m = new FormModel().add(FormField.text("a", "A", ""));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> m.value("nope"));
    }

    @Test
    void renderMasksPasswordAndShowsWidgets() {
        FormModel m = new FormModel()
                .add(FormField.text("name", "名称", "src"))
                .add(FormField.password("pwd", "密码").required())
                .add(FormField.bool("clean", "覆盖模式", true))
                .add(FormField.select("role", "角色", List.of(
                        new FormField.Choice("SOURCE", "源库")), null))
                .add(FormField.text("tables", "迁移表", "未选择").readOnly());
        m.set("pwd", "secret");
        FormScreen form = new FormScreen("测试表单", m, (model, errorSink) -> {
        });
        assertThat(form.title()).isEqualTo("测试表单");
        Frame f = new Frame(100, 20);
        form.render(f);
        String text = String.join("\n", f.lines());
        assertThat(text).contains("******");
        assertThat(text).doesNotContain("secret");
        assertThat(text).contains("[x] 是");
        assertThat(text).contains("◂ 源库 ▸");
    }

    @Test
    void editingTextAndSubmitting() {
        FormModel m = new FormModel().add(FormField.text("name", "名称", "abc").required());
        List<String> submitted = new java.util.ArrayList<>();
        FormScreen form = new FormScreen("表单", m, (model, errorSink) -> submitted.add(model.value("name")));
        TuiApp app = new TuiApp(null);
        app.push(form);
        // Enter 进入编辑，退格清空后输入 xy，Enter 确认并移动到下一字段，Ctrl+S 提交
        form.onKey(Key.of(Key.Kind.ENTER));
        form.onKey(Key.of(Key.Kind.BACKSPACE));
        form.onKey(Key.of(Key.Kind.BACKSPACE));
        form.onKey(Key.of(Key.Kind.BACKSPACE));
        form.onKey(Key.of('x'));
        form.onKey(Key.of('y'));
        form.onKey(Key.of(Key.Kind.ENTER));
        form.onKey(Key.of(Key.Kind.CTRL_S));
        assertThat(submitted).containsExactly("xy");
    }

    @Test
    void validationErrorKeepsInputAndRendersError() {
        FormModel m = new FormModel().add(FormField.text("name", "名称", "abc").required());
        List<String> submitted = new java.util.ArrayList<>();
        FormScreen form = new FormScreen("表单", m, (model, errorSink) -> submitted.add(model.value("name")));
        TuiApp app = new TuiApp(null);
        app.push(form);
        form.onKey(Key.of(Key.Kind.ENTER));
        form.onKey(Key.of(Key.Kind.BACKSPACE));
        form.onKey(Key.of(Key.Kind.BACKSPACE));
        form.onKey(Key.of(Key.Kind.BACKSPACE));
        form.onKey(Key.of(Key.Kind.ENTER));
        form.onKey(Key.of(Key.Kind.CTRL_S));
        assertThat(submitted).isEmpty();
        assertThat(m.value("name")).isEmpty();
        Frame f = new Frame(100, 20);
        form.render(f);
        assertThat(String.join("\n", f.lines())).contains("名称不能为空");
    }

    @Test
    void selectingOptionUpdatesField() {
        FormModel m = new FormModel()
                .add(FormField.select("role", "角色", List.of(
                        new FormField.Choice("SOURCE", "源库"),
                        new FormField.Choice("TARGET", "目标库")), "SOURCE"));
        FormScreen form = new FormScreen("表单", m, (model, errorSink) -> {
        });
        TuiApp app = new TuiApp(null);
        app.push(form);
        form.onKey(Key.of(Key.Kind.ENTER));
        // 此时栈顶是选项屏
        Screen picker = app.top();
        assertThat(picker).isInstanceOf(OptionPickerScreen.class);
        picker.onKey(Key.of(Key.Kind.DOWN));
        picker.onKey(Key.of(Key.Kind.ENTER));
        assertThat(m.value("role")).isEqualTo("TARGET");
        assertThat(app.top()).isSameAs(form);
    }

    @Test
    void boolToggleWithSpace() {
        FormModel m = new FormModel().add(FormField.bool("clean", "覆盖模式", true));
        FormScreen form = new FormScreen("表单", m, (model, errorSink) -> {
        });
        TuiApp app = new TuiApp(null);
        app.push(form);
        form.onKey(Key.of(' '));
        assertThat(m.getBool("clean")).isFalse();
        form.onKey(Key.of(' '));
        assertThat(m.getBool("clean")).isTrue();
    }

    @Test
    void escapeCancelsEditingWithoutChangingValue() {
        FormModel m = new FormModel().add(FormField.text("name", "名称", "abc"));
        FormScreen form = new FormScreen("表单", m, (model, errorSink) -> {
        });
        TuiApp app = new TuiApp(null);
        app.push(new Screen() {
            @Override
            public String title() {
                return "root";
            }

            @Override
            public void render(Frame frame) {
            }

            @Override
            public void onKey(Key key) {
            }
        });
        app.push(form);
        form.onKey(Key.of(Key.Kind.ENTER));
        form.onKey(Key.of('z'));
        form.onKey(Key.of(Key.Kind.ESC));
        assertThat(m.value("name")).isEqualTo("abc");
        assertThat(app.top()).isSameAs(form);
        form.onKey(Key.of(Key.Kind.ESC));
        assertThat(app.top()).isNotSameAs(form);
    }
}

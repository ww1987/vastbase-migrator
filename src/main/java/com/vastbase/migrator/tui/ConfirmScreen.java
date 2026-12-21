package com.vastbase.migrator.tui;

import java.util.function.Consumer;

/** 确认屏：Y/Enter 确认，N/Esc 取消。 */
public class ConfirmScreen extends Screen {

    private final String screenTitle;
    private final String message;
    private final Consumer<Boolean> onChoice;

    public ConfirmScreen(String title, String message, Consumer<Boolean> onChoice) {
        this.screenTitle = title;
        this.message = message;
        this.onChoice = onChoice;
    }

    @Override
    public String title() {
        return screenTitle;
    }

    @Override
    public String help() {
        return "Y/Enter 确认  N/Esc 取消";
    }

    @Override
    public void onKey(Key key) {
        if (key.isCharIgnoreCase('y') || key.is(Key.Kind.ENTER)) {
            app.pop();
            onChoice.accept(true);
        } else if (key.isCharIgnoreCase('n') || key.is(Key.Kind.ESC)) {
            app.pop();
            if (onChoice != null) {
                onChoice.accept(false);
            }
        }
    }

    @Override
    public void render(Frame frame) {
        frame.addBlank();
        for (String line : Ui.wrapLines(message, frame.width() - 4)) {
            frame.add(" " + line);
        }
        frame.addBlank();
        frame.add("  [Y] 确认    [N] 取消");
    }
}

package com.vastbase.migrator.tui;

/** DDL 补建入口：选择已完成的比对任务。 */
public class DdlPickerScreen extends ComparePickerScreen {

    public DdlPickerScreen() {
        super("DDL 补建 - 选择已完成比对任务", id -> {
        });
    }

    @Override
    protected void pick(long compareTaskId) {
        app.push(new DdlScreen(compareTaskId));
    }
}

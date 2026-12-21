package com.vastbase.migrator.tui;

/** TUI 屏幕基类：所有屏幕逻辑只在 UI 线程执行。 */
public abstract class Screen {

    protected TuiApp app;
    boolean alive = true;

    void attach(TuiApp app) {
        this.app = app;
        this.alive = true;
    }

    void detach() {
        this.alive = false;
    }

    public abstract String title();

    public abstract void render(Frame frame);

    public abstract void onKey(Key key);

    public void onTick() {
    }

    public boolean live() {
        return false;
    }

    public String help() {
        return "";
    }

    public void onEnter() {
    }

    public void onExit() {
    }

    /** 从上层屏幕返回时触发，可用于刷新数据。 */
    public void onResume() {
    }
}

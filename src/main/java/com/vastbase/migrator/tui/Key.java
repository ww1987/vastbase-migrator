package com.vastbase.migrator.tui;

/** 归一化按键。 */
public final class Key {

    public enum Kind {
        CHAR, UP, DOWN, LEFT, RIGHT, PAGE_UP, PAGE_DOWN, HOME, END,
        ENTER, ESC, TAB, BACKSPACE, DELETE, CTRL_C, CTRL_S, UNKNOWN
    }

    private final Kind kind;
    private final char ch;

    private Key(Kind kind, char ch) {
        this.kind = kind;
        this.ch = ch;
    }

    public static Key of(Kind kind) {
        return new Key(kind, '\0');
    }

    public static Key of(char ch) {
        return new Key(Kind.CHAR, ch);
    }

    public Kind kind() {
        return kind;
    }

    public char ch() {
        return ch;
    }

    public boolean is(Kind k) {
        return kind == k;
    }

    public boolean isChar(char c) {
        return kind == Kind.CHAR && ch == c;
    }

    public boolean isCharIgnoreCase(char c) {
        return kind == Kind.CHAR && Character.toLowerCase(ch) == Character.toLowerCase(c);
    }
}

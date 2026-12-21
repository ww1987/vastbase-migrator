package com.vastbase.migrator.tui;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TableListTest {

    private TableList tableWith(int n) {
        TableList t = new TableList(List.of("ID", "名称"), 4, 10);
        List<List<String>> rows = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            rows.add(List.of(String.valueOf(i), "row-" + i));
        }
        t.setRows(rows);
        return t;
    }

    @Test
    void navigationKeysMoveSelectionWithinBounds() {
        TableList t = tableWith(30);
        assertThat(t.selectedIndex()).isZero();
        assertThat(t.handleKey(Key.of(Key.Kind.UP))).isTrue();
        assertThat(t.selectedIndex()).isZero();
        t.handleKey(Key.of(Key.Kind.DOWN));
        assertThat(t.selectedIndex()).isEqualTo(1);
        t.handleKey(Key.of(Key.Kind.PAGE_DOWN));
        assertThat(t.selectedIndex()).isEqualTo(11);
        t.handleKey(Key.of(Key.Kind.END));
        assertThat(t.selectedIndex()).isEqualTo(29);
        t.handleKey(Key.of(Key.Kind.DOWN));
        assertThat(t.selectedIndex()).isEqualTo(29);
        t.handleKey(Key.of(Key.Kind.PAGE_UP));
        assertThat(t.selectedIndex()).isEqualTo(19);
        t.handleKey(Key.of(Key.Kind.HOME));
        assertThat(t.selectedIndex()).isZero();
        assertThat(t.selected()).containsExactly("0", "row-0");
    }

    @Test
    void emptyTableIgnoresNavigation() {
        TableList t = new TableList(List.of("A"), 5);
        assertThat(t.isEmpty()).isTrue();
        assertThat(t.selected()).isNull();
        assertThat(t.handleKey(Key.of(Key.Kind.DOWN))).isFalse();
        Frame f = new Frame(40, 5);
        t.render(f, 3, "暂无数据");
        assertThat(f.lines()).anyMatch(l -> l.contains("暂无数据"));
    }

    @Test
    void renderScrollsToKeepSelectionVisible() {
        TableList t = tableWith(30);
        for (int i = 0; i < 12; i++) {
            t.handleKey(Key.of(Key.Kind.DOWN));
        }
        Frame f = new Frame(40, 6);
        int used = t.render(f, 5, "空");
        assertThat(used).isEqualTo(5);
        String joined = String.join("\n", f.lines());
        assertThat(joined).contains("row-12");
        assertThat(joined).doesNotContain("row-0 ");
    }

    @Test
    void resetRowsResetsSelectionAndOffset() {
        TableList t = tableWith(30);
        t.handleKey(Key.of(Key.Kind.END));
        t.resetRows(List.of(List.of("1", "a"), List.of("2", "b")));
        assertThat(t.selectedIndex()).isZero();
        assertThat(t.size()).isEqualTo(2);
        Frame f = new Frame(40, 5);
        t.render(f, 4, "空");
        assertThat(String.join("\n", f.lines())).contains("a").doesNotContain("row-29");
    }

    @Test
    void setRowsClampsSelectionWhenRowsShrink() {
        TableList t = tableWith(10);
        t.handleKey(Key.of(Key.Kind.END));
        t.setRows(List.of(List.of("1", "x")));
        assertThat(t.selectedIndex()).isZero();
        assertThat(t.selected()).containsExactly("1", "x");
    }

    @Test
    void cjkCellsAreAlignedByDisplayWidth() {
        TableList t = new TableList(List.of("名称"), 8);
        t.setRows(List.of(List.of("中文名")));
        String row = t.rowText(List.of("中文名"));
        assertThat(Ui.width(row)).isEqualTo(8);
    }
}

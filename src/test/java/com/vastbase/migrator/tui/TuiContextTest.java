package com.vastbase.migrator.tui;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/** 验证非 Web（Spring 非 Servlet）模式下 TUI 所需 bean 可正常装配。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "spring.datasource.url=jdbc:h2:mem:tui_context_test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
class TuiContextTest {

    @Autowired
    private ApplicationContext context;

    @Autowired
    private TuiApp tuiApp;

    @Autowired
    private ReportStore reportStore;

    @Test
    void nonWebContextLoadsWithTuiBeans() {
        assertThat(tuiApp).isNotNull();
        assertThat(context.getBean(ReportStore.class)).isSameAs(reportStore);
        assertThat(reportStore.list(null, null)).isNotNull();
    }

    @Test
    void tuiFlagDetectionAndStripping() {
        assertThat(TuiApp.isTuiRequested(new String[]{"--server.port=0"})).isFalse();
        assertThat(TuiApp.isTuiRequested(null)).isFalse();
        assertThat(TuiApp.isTuiRequested(new String[]{"--tui", "--spring.profiles.active=dev"})).isTrue();
        String[] stripped = TuiApp.stripTuiArg(new String[]{"--tui", "--a=1"});
        assertThat(stripped).containsExactly("--a=1");
    }

    private record ScreenCase(Screen screen, String expected) {
    }

    @Test
    void screensRenderHeadlessWithEmptyData() {
        TuiApp app = new TuiApp(context);
        ScreenCase[] cases = {
                new ScreenCase(new MainMenuScreen(), null),
                new ScreenCase(new DashboardScreen(), "关键指标"),
                new ScreenCase(new ConnectionScreen(), "暂无连接"),
                new ScreenCase(new ToolCheckScreen(), null),
                new ScreenCase(new CompareScreen(), "暂无比对任务"),
                new ScreenCase(new DdlPickerScreen(), "暂无已完成的比对任务"),
                new ScreenCase(new MigrateScreen(), "暂无迁移任务"),
                new ScreenCase(new MigrateCreateScreen(), null),
                new ScreenCase(new VerifyScreen(null), "暂无校验任务"),
                new ScreenCase(new ReportScreen(), "暂无报告"),
                new ScreenCase(new RecheckScreen(null), "暂无已完成的复检任务")
        };
        for (ScreenCase entry : cases) {
            Screen screen = entry.screen();
            app.push(screen);
            Frame frame = new Frame(120, 32);
            screen.render(frame);
            assertThat(frame.lines()).isNotEmpty();
            if (entry.expected() != null) {
                String text = String.join("\n", frame.lines());
                assertThat(text).as(screen.getClass().getSimpleName()).contains(entry.expected());
            }
            screen.onKey(Key.of(Key.Kind.ESC));
        }
    }
}

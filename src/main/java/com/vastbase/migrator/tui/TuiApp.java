package com.vastbase.migrator.tui;

import com.vastbase.migrator.common.BusinessException;
import com.vastbase.migrator.common.UserFriendlyError;
import org.jline.terminal.Attributes;
import org.jline.terminal.Size;
import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.jline.utils.NonBlockingReader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 内嵌 TUI 运行时：终端生命周期、事件循环、屏幕栈、后台任务与提示。 */
@Component
public class TuiApp {

    private static final Logger log = LoggerFactory.getLogger(TuiApp.class);
    private static final String TUI_FLAG = "--tui";

    private final ApplicationContext context;
    private final Deque<Screen> stack = new ArrayDeque<>();
    private final ConcurrentLinkedQueue<Runnable> uiQueue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger busyCount = new AtomicInteger();

    private ExecutorService background;
    private volatile boolean running;
    private volatile boolean dirty = true;
    private volatile boolean resizePending = false;
    private volatile String busyLabel = "";
    private String toast;
    private boolean toastError;
    private long toastUntil;

    public TuiApp(ApplicationContext context) {
        this.context = context;
    }

    public static boolean isTuiRequested(String[] args) {
        if (args == null) {
            return false;
        }
        for (String a : args) {
            if (TUI_FLAG.equals(a)) {
                return true;
            }
        }
        return false;
    }

    public static String[] stripTuiArg(String[] args) {
        List<String> kept = new ArrayList<>();
        if (args != null) {
            for (String a : args) {
                if (!TUI_FLAG.equals(a)) {
                    kept.add(a);
                }
            }
        }
        return kept.toArray(new String[0]);
    }

    public <T> T bean(Class<T> type) {
        return context.getBean(type);
    }

    public static String userMessage(Throwable t) {
        if (t instanceof BusinessException be && be.getMessage() != null && !be.getMessage().isBlank()) {
            return be.getMessage();
        }
        return UserFriendlyError.toUserMessage(t);
    }

    // ---------- 主循环 ----------

    public int run() {
        Terminal terminal;
        try {
            terminal = TerminalBuilder.builder().system(true).build();
        } catch (Exception e) {
            log.warn("初始化终端失败", e);
            System.err.println("TUI 模式需要在交互式终端中运行（请直接在终端中执行 java -jar vastbase-migrator-0.1.0-SNAPSHOT.jar --tui）");
            return 1;
        }
        boolean enteredScreen = false;
        Attributes originalAttributes = null;
        try {
            String type = terminal.getType();
            if (System.console() == null || type == null || "dumb".equalsIgnoreCase(type)
                    || terminal.getSize().getColumns() <= 0) {
                System.err.println("TUI 模式需要在交互式终端中运行（请直接在终端中执行 java -jar vastbase-migrator-0.1.0-SNAPSHOT.jar --tui）");
                return 1;
            }
            background = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "tui-bg");
                t.setDaemon(true);
                return t;
            });
            originalAttributes = terminal.enterRawMode();
            PrintWriter out = terminal.writer();
            out.print("\u001b[?1049h\u001b[?25l");
            out.flush();
            enteredScreen = true;
            terminal.handle(Terminal.Signal.WINCH, sig -> resizePending = true);

            push(new MainMenuScreen());
            running = true;
            long lastTick = 0;
            while (running) {
                Runnable queued;
                while ((queued = uiQueue.poll()) != null) {
                    try {
                        queued.run();
                    } catch (Exception e) {
                        log.warn("TUI 回调执行失败", e);
                        toastError(userMessage(e));
                    }
                    dirty = true;
                }
                long now = System.currentTimeMillis();
                Screen top = stack.peek();
                if (top != null && top.live() && now - lastTick >= 400) {
                    lastTick = now;
                    try {
                        top.onTick();
                    } catch (Exception e) {
                        log.warn("TUI 刷新失败", e);
                        toastError(userMessage(e));
                    }
                    dirty = true;
                }
                if (toast != null && now > toastUntil) {
                    toast = null;
                    dirty = true;
                }
                if (dirty || resizePending) {
                    resizePending = false;
                    render(terminal);
                    dirty = false;
                }
                int c;
                try {
                    c = terminal.reader().read(150);
                } catch (IOException e) {
                    break;
                }
                if (c == NonBlockingReader.READ_EXPIRED) {
                    continue;
                }
                if (c == NonBlockingReader.EOF) {
                    break;
                }
                Key key = decodeKey(terminal, c);
                if (key.is(Key.Kind.CTRL_C)) {
                    requestExit();
                    dirty = true;
                    continue;
                }
                top = stack.peek();
                if (top == null) {
                    break;
                }
                try {
                    top.onKey(key);
                } catch (Exception e) {
                    log.warn("TUI 操作失败", e);
                    toastError(userMessage(e));
                }
                dirty = true;
            }
            return 0;
        } catch (Exception e) {
            log.error("TUI 运行异常", e);
            return 1;
        } finally {
            running = false;
            if (enteredScreen) {
                try {
                    PrintWriter out = terminal.writer();
                    out.print("\u001b[0m\u001b[?25h\u001b[?1049l");
                    out.flush();
                } catch (Exception ignored) {
                    // 终端恢复失败时忽略
                }
            }
            if (originalAttributes != null) {
                try {
                    terminal.setAttributes(originalAttributes);
                } catch (Exception ignored) {
                    // 属性恢复失败时忽略
                }
            }
            try {
                terminal.close();
            } catch (Exception ignored) {
                // 关闭失败时忽略
            }
            if (background != null) {
                background.shutdownNow();
            }
        }
    }

    private void render(Terminal terminal) {
        Size size = terminal.getSize();
        int w = size.getColumns();
        int h = size.getRows();
        if (w < 100 || h < 28) {
            writeScreen(terminal, List.of("",
                    Ui.fit(" 终端窗口过小，请放大终端窗口", w),
                    Ui.fit(" 建议至少 100x28，当前 " + w + "x" + h, w)));
            return;
        }
        Screen top = stack.peek();
        if (top == null) {
            return;
        }
        Frame content = new Frame(w, h - 2);
        try {
            top.render(content);
        } catch (Exception e) {
            log.warn("TUI 渲染失败", e);
            content.fillBlank();
            content.lines().clear();
            for (String line : Ui.wrapLines("界面渲染失败: " + userMessage(e), w - 2)) {
                content.add(" " + line);
            }
        }
        content.fillBlank();
        List<String> out = new ArrayList<>(h);
        out.add("\u001b[7m" + Ui.fit(" Vastbase 迁移工作台 TUI  › " + breadcrumb(), w) + "\u001b[0m");
        out.addAll(content.lines().subList(0, Math.min(h - 2, content.lines().size())));
        String footer;
        if (busyCount.get() > 0) {
            footer = " 处理中[" + busyLabel + "]…  " + top.help();
            out.add("\u001b[33m" + Ui.fit(footer, w) + "\u001b[0m");
        } else if (toast != null) {
            footer = (toastError ? " 错误: " : " ") + toast + (top.help().isEmpty() ? "" : "  |  " + top.help());
            out.add((toastError ? "\u001b[31m" : "\u001b[32m") + Ui.fit(footer, w) + "\u001b[0m");
        } else {
            out.add(Ui.fit(" " + top.help(), w));
        }
        writeScreen(terminal, out);
    }

    private void writeScreen(Terminal terminal, List<String> lines) {
        Size size = terminal.getSize();
        int h = size.getRows();
        StringBuilder sb = new StringBuilder();
        sb.append("\u001b[H");
        for (int i = 0; i < h; i++) {
            if (i < lines.size()) {
                sb.append(lines.get(i));
            }
            sb.append("\u001b[K");
            if (i < h - 1) {
                sb.append("\r\n");
            }
        }
        PrintWriter out = terminal.writer();
        out.print(sb);
        out.flush();
    }

    private Key decodeKey(Terminal terminal, int c) throws IOException {
        NonBlockingReader reader = terminal.reader();
        if (c == 27) {
            int next = reader.peek(30);
            if (next == '[' || next == 'O') {
                reader.read(30);
                StringBuilder seq = new StringBuilder();
                while (seq.length() < 8) {
                    int n = reader.peek(20);
                    if (n == NonBlockingReader.READ_EXPIRED || n == NonBlockingReader.EOF) {
                        break;
                    }
                    int got = reader.read(20);
                    if (got < 0) {
                        break;
                    }
                    seq.append((char) got);
                    char last = (char) got;
                    if (Character.isLetter(last) || last == '~') {
                        break;
                    }
                }
                return mapSequence(seq.toString());
            }
            return Key.of(Key.Kind.ESC);
        }
        if (c == '\r' || c == '\n') {
            return Key.of(Key.Kind.ENTER);
        }
        if (c == '\t') {
            return Key.of(Key.Kind.TAB);
        }
        if (c == 127 || c == 8) {
            return Key.of(Key.Kind.BACKSPACE);
        }
        if (c == 3) {
            return Key.of(Key.Kind.CTRL_C);
        }
        if (c == 19) {
            return Key.of(Key.Kind.CTRL_S);
        }
        if (c >= 32) {
            return Key.of((char) c);
        }
        return Key.of(Key.Kind.UNKNOWN);
    }

    private Key mapSequence(String seq) {
        return switch (seq) {
            case "A" -> Key.of(Key.Kind.UP);
            case "B" -> Key.of(Key.Kind.DOWN);
            case "C" -> Key.of(Key.Kind.RIGHT);
            case "D" -> Key.of(Key.Kind.LEFT);
            case "H", "1~", "7~" -> Key.of(Key.Kind.HOME);
            case "F", "4~", "8~" -> Key.of(Key.Kind.END);
            case "5~" -> Key.of(Key.Kind.PAGE_UP);
            case "6~" -> Key.of(Key.Kind.PAGE_DOWN);
            case "3~" -> Key.of(Key.Kind.DELETE);
            default -> Key.of(Key.Kind.UNKNOWN);
        };
    }

    // ---------- 屏幕栈 ----------

    public void push(Screen screen) {
        screen.attach(this);
        stack.push(screen);
        markDirty();
        try {
            screen.onEnter();
        } catch (Exception e) {
            log.warn("TUI 页面加载失败", e);
            toastError(userMessage(e));
        }
    }

    public void pop() {
        if (stack.size() <= 1) {
            return;
        }
        Screen s = stack.pop();
        s.detach();
        try {
            s.onExit();
        } catch (Exception e) {
            log.warn("TUI 页面退出处理失败", e);
        }
        Screen now = stack.peek();
        if (now != null) {
            try {
                now.onResume();
            } catch (Exception e) {
                log.warn("TUI 页面恢复失败", e);
                toastError(userMessage(e));
            }
        }
        markDirty();
    }

    public Screen top() {
        return stack.peek();
    }

    private String breadcrumb() {
        List<String> names = new ArrayList<>();
        Iterator<Screen> it = stack.descendingIterator();
        while (it.hasNext()) {
            names.add(Ui.sanitize(it.next().title()));
        }
        return String.join(" › ", names);
    }

    public void markDirty() {
        dirty = true;
    }

    // ---------- 提示与确认 ----------

    public void toast(String message) {
        this.toast = Ui.sanitize(message);
        this.toastError = false;
        this.toastUntil = System.currentTimeMillis() + 8000;
        markDirty();
    }

    public void toastError(String message) {
        this.toast = Ui.sanitize(message == null || message.isBlank() ? "操作失败" : message);
        this.toastError = true;
        this.toastUntil = System.currentTimeMillis() + 12000;
        markDirty();
    }

    public void confirm(String title, String message, Runnable onYes) {
        push(new ConfirmScreen(title, message, ok -> {
            if (Boolean.TRUE.equals(ok) && onYes != null) {
                try {
                    onYes.run();
                } catch (Exception e) {
                    log.warn("TUI 确认操作失败", e);
                    toastError(userMessage(e));
                }
            }
        }));
    }

    public void requestExit() {
        int active = countActiveTasks();
        if (active > 0) {
            confirm("退出确认", "存在 " + active + " 个排队中/执行中的任务。退出将中止当前进程，任务状态可能残留为执行中。\n确认退出？",
                    () -> running = false);
        } else {
            running = false;
        }
    }

    private int countActiveTasks() {
        try {
            Integer n = bean(JdbcTemplate.class).queryForObject(
                    "SELECT COUNT(*) FROM task WHERE status IN ('PENDING','RUNNING')", Integer.class);
            return n == null ? 0 : n;
        } catch (Exception e) {
            return 0;
        }
    }

    // ---------- 后台执行 ----------

    public <T> void runBackground(Screen owner, String label, Supplier<T> work,
                                  Consumer<T> onSuccess, Consumer<Throwable> onError) {
        if (background == null || background.isShutdown()) {
            return;
        }
        busyCount.incrementAndGet();
        busyLabel = label == null ? "" : label;
        markDirty();
        try {
            background.submit(() -> {
                try {
                    T result = work.get();
                    uiQueue.add(() -> {
                        busyCount.decrementAndGet();
                        markDirty();
                        if (owner != null && owner.alive) {
                            try {
                                onSuccess.accept(result);
                            } catch (Exception e) {
                                log.warn("TUI 后台回调失败", e);
                                toastError(userMessage(e));
                            }
                        }
                    });
                } catch (Throwable t) {
                    log.warn("TUI 后台操作失败 label={}", label, t);
                    uiQueue.add(() -> {
                        busyCount.decrementAndGet();
                        markDirty();
                        if (owner != null && owner.alive) {
                            try {
                                onError.accept(t);
                            } catch (Exception e) {
                                toastError(userMessage(e));
                            }
                        }
                    });
                }
            });
        } catch (RuntimeException e) {
            busyCount.decrementAndGet();
            toastError(userMessage(e));
        }
    }

    // ---------- 导出路径 ----------

    public interface PathWriter {
        String write(Path target) throws IOException;
    }

    /** 弹出路径输入屏：目标已存在则确认覆盖；writer 返回成功提示文本。 */
    public void promptExport(String title, String label, String defaultPath, PathWriter writer) {
        push(new PromptScreen(title, label, defaultPath, input -> {
            String raw = input == null ? "" : input.trim();
            if (raw.isEmpty()) {
                toastError("目标路径不能为空");
                return;
            }
            Path target;
            try {
                target = Path.of(raw).toAbsolutePath();
            } catch (Exception e) {
                toastError("目标路径非法，请重新输入");
                return;
            }
            if (Files.exists(target)) {
                confirm("覆盖确认", "目标文件已存在：\n" + target + "\n是否覆盖？", () -> writeTo(target, writer));
            } else {
                writeTo(target, writer);
            }
        }));
    }

    private void writeTo(Path target, PathWriter writer) {
        try {
            String msg = writer.write(target);
            toast(msg);
        } catch (Exception e) {
            log.warn("导出文件失败 target={}", target, e);
            toastError("文件写入失败，请检查目标路径与写入权限");
        }
    }
}

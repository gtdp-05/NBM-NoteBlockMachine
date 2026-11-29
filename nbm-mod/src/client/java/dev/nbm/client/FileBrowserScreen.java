package dev.nbm.client;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/**
 * 游戏内文件浏览器
 *
 * 为什么不用 AWT 的 FileDialog：
 *   Minecraft 用 LWJGL 管窗口，AWT 的模态对话框抢不到焦点，
 *   独显全屏下甚至完全不显示。玩家点了按钮什么都不发生。
 *   所以自绘一个，纯 Minecraft 渲染。
 *
 * 布局（y 从 20 起）：
 *   20  [路径输入框 ......................] [转到] [↑上级]
 *   48  [C:] [D:] ...
 *   72  ┌ 列表 ──────────────────────────┐
 *       │ [..] 上级目录                   │
 *       │ [目录] xxx                      │
 *       │         song.nbs                │
 *       └─────────────────────────────────┘
 *   h-48  状态文字
 *   h-30  [搜索本机 .nbs]        [选择] [取消]
 */
public class FileBrowserScreen extends Screen {

    private static final int ROW_H = 18;
    private static final String[] DRIVES = {"C:\\", "D:\\", "E:\\", "F:\\"};

    private final Screen parent;
    private final Consumer<String> onPick;

    private File dir;
    private final List<Entry> entries = new ArrayList<>();
    private int selected = -1;
    private int scroll = 0;

    private TextFieldWidget pathField;
    private String status = "";
    private boolean searchMode = false;
    private boolean searching = false;

    private record Entry(File file, boolean isDir) {
    }

    public FileBrowserScreen(Screen parent, Consumer<String> onPick) {
        super(Text.literal("选择 .nbs 文件"));
        this.parent = parent;
        this.onPick = onPick;
        File start = new File(System.getProperty("user.home", "."));
        for (String guess : new String[]{"Downloads", "下载", "Music", "音乐", "Desktop", "桌面"}) {
            File g = new File(start, guess);
            if (g.isDirectory()) {
                start = g;
                break;
            }
        }
        this.dir = start;
    }

    // ---------------- 初始化 ----------------

    @Override
    protected void init() {
        // 路径框：给右边两个按钮留 84px，否则会盖住点不到
        pathField = new TextFieldWidget(textRenderer, 20, 20, width - 20 - 88, 16,
                Text.literal("路径"));
        pathField.setMaxLength(512);
        pathField.setText(dir.getAbsolutePath());
        addDrawableChild(pathField);

        addDrawableChild(ButtonWidget.builder(Text.literal("转到"),
                        b -> navigateTo(pathField.getText()))
                .dimensions(width - 104, 20, 46, 16).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("↑上级"), b -> goUp())
                .dimensions(width - 54, 20, 40, 16).build());

        // 盘符：真按钮，放在路径框下一行，不和底部主按钮抢位置
        int bx = 20;
        for (String d : DRIVES) {
            final String dd = d;
            if (!new File(d).exists()) continue;
            addDrawableChild(ButtonWidget.builder(Text.literal(d.substring(0, 2)),
                            b -> navigateTo(dd))
                    .dimensions(bx, 42, 32, 16).build());
            bx += 36;
        }

        // 底部主按钮：独占最后一行
        int by = height - 30;
        addDrawableChild(ButtonWidget.builder(Text.literal("搜索本机 .nbs"),
                        b -> searchAll())
                .dimensions(20, by, 120, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("选择"), b -> confirm())
                .dimensions(width - 188, by, 80, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("取消"), b -> close())
                .dimensions(width - 100, by, 80, 20).build());
    }

    // ---------------- 导航 ----------------

    private void goUp() {
        File up = dir.getParentFile();
        if (up != null) navigateTo(up.getAbsolutePath());
        else status = "已经是根目录了";
    }

    private void navigateTo(String path) {
        if (path == null || path.isBlank()) return;
        File f = new File(path.trim().replace("\"", ""));
        if (f.isDirectory()) {
            dir = f;
            searchMode = false;
            selected = -1;
            scroll = 0;
            if (pathField != null) pathField.setText(dir.getAbsolutePath());
            scan();
        } else if (f.isFile()) {
            File parentDir = f.getParentFile();
            if (parentDir != null && parentDir.isDirectory()) {
                dir = parentDir;
                searchMode = false;
                if (pathField != null) pathField.setText(dir.getAbsolutePath());
                scan();
                for (int i = 0; i < entries.size(); i++) {
                    if (entries.get(i).file().getName().equalsIgnoreCase(f.getName())) {
                        selected = i;
                        scrollTo(i);
                        break;
                    }
                }
            }
        } else {
            status = "路径不存在";
        }
    }

    private void scan() {
        searchMode = false;
        entries.clear();
        // 第一项固定是上级目录
        File upDir = dir.getParentFile();
        if (upDir != null) entries.add(new Entry(upDir, true));

        File[] list = dir.listFiles();
        if (list == null) {
            status = "没有权限读取这个目录";
            return;
        }
        List<Entry> dirs = new ArrayList<>();
        List<Entry> files = new ArrayList<>();
        for (File f : list) {
            String name = f.getName();
            if (name.startsWith(".")) continue;
            if (f.isDirectory()) dirs.add(new Entry(f, true));
            else if (name.toLowerCase().endsWith(".nbs")) files.add(new Entry(f, false));
        }
        dirs.sort(Comparator.comparing(a -> a.file().getName().toLowerCase()));
        files.sort(Comparator.comparing(a -> a.file().getName().toLowerCase()));
        entries.addAll(dirs);
        entries.addAll(files);
        status = entries.size() <= 1 ? "这里没有 .nbs" : entries.size() + " 项";
    }

    /** 扫描常见目录，只列 .nbs */
    private void searchAll() {
        if (searching) return;
        searching = true;
        searchMode = true;
        entries.clear();
        selected = -1;
        scroll = 0;
        status = "搜索中…";

        new Thread(() -> {
            List<File> found = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            String home = System.getProperty("user.home", ".");
            String[] roots = {
                    home + "/Downloads", home + "/下载",
                    home + "/Desktop", home + "/桌面",
                    home + "/Music", home + "/音乐",
                    home + "/Documents", home + "/文档",
                    home,
                    ".minecraft",
            };
            for (String r : roots) {
                File d = new File(r);
                if (d.isDirectory()) walk(d, 4, found, seen);
            }
            found.sort(Comparator.comparing(f -> f.getName().toLowerCase()));
            final List<File> res = found;
            if (client != null) {
                client.execute(() -> {
                    entries.clear();
                    for (File f : res) entries.add(new Entry(f, false));
                    searching = false;
                    status = res.isEmpty() ? "没找到 .nbs，试试手动翻目录"
                            : "找到 " + res.size() + " 个 .nbs";
                });
            }
        }, "nbm-search").start();
    }

    private static void walk(File dir, int depth, List<File> out, java.util.Set<String> seen) {
        if (depth < 0 || out.size() >= 500) return;
        String key;
        try {
            key = dir.getCanonicalPath();
        } catch (Exception e) {
            key = dir.getAbsolutePath();
        }
        if (!seen.add(key)) return;

        File[] list = dir.listFiles();
        if (list == null) return;
        for (File f : list) {
            String n = f.getName();
            if (n.startsWith(".")) continue;
            if (f.isDirectory()) {
                if (n.equalsIgnoreCase("node_modules") || n.equalsIgnoreCase("AppData")
                        || n.equalsIgnoreCase("Windows") || n.equalsIgnoreCase("Program Files")
                        || n.equalsIgnoreCase("$Recycle.Bin")) {
                    continue;
                }
                walk(f, depth - 1, out, seen);
            } else if (n.toLowerCase().endsWith(".nbs")) {
                out.add(f);
            }
        }
    }

    private void confirm() {
        if (selected < 0 || selected >= entries.size()) {
            status = "先选一个 .nbs 文件";
            return;
        }
        Entry e = entries.get(selected);
        if (e.isDir()) {
            navigateTo(e.file().getAbsolutePath());
            return;
        }
        String path = e.file().getAbsolutePath();
        close();
        onPick.accept(path);
    }

    // ---------------- 列表尺寸 ----------------

    private int listTop() {
        return 68;
    }

    private int visibleRows() {
        return Math.max(1, (height - listTop() - 54) / ROW_H);
    }

    private void scrollTo(int idx) {
        int vis = visibleRows();
        if (idx < scroll) scroll = idx;
        else if (idx >= scroll + vis) scroll = idx - vis + 1;
        scroll = Math.max(0, Math.min(scroll, Math.max(0, entries.size() - vis)));
    }

    // ---------------- 渲染 ----------------

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        super.render(ctx, mouseX, mouseY, delta);
        ctx.drawCenteredTextWithShadow(textRenderer, title, width / 2, 6, 0xFFFFFF);

        int top = listTop();
        int vis = visibleRows();
        int left = 20;
        int right = width - 20;

        ctx.fill(left - 2, top - 2, right + 2, top + vis * ROW_H + 2, 0x88000000);

        int from = Math.min(scroll, Math.max(0, entries.size() - vis));
        for (int i = from; i < Math.min(entries.size(), from + vis); i++) {
            Entry e = entries.get(i);
            int y = top + (i - from) * ROW_H;
            boolean sel = i == selected;
            if (sel) ctx.fill(left - 2, y - 2, right + 2, y + ROW_H - 4, 0x55FFAA00);

            String nm = e.file().getName();
            if (nm.isEmpty()) nm = e.file().getAbsolutePath();
            boolean isUp = e.isDir() && dir.getParentFile() != null
                    && e.file().equals(dir.getParentFile());
            String label;
            if (isUp) {
                label = "[..]  上级目录";
            } else if (e.isDir()) {
                label = "[目录] " + nm;
            } else if (searchMode) {
                label = "        " + shortDir(e.file().getParentFile()) + "\\" + nm;
            } else {
                label = "        " + nm;
            }
            int color = isUp ? 0xAAAAAA : (e.isDir() ? 0x88CCFF : (sel ? 0xFFD080 : 0xCCCCCC));
            ctx.drawTextWithShadow(textRenderer, Text.literal(label), left, y, color);
        }

        if (entries.isEmpty() && !searching) {
            ctx.drawCenteredTextWithShadow(textRenderer,
                    Text.literal(status), width / 2, top + 20, 0x888888);
        }

        ctx.drawTextWithShadow(textRenderer,
                Text.literal((searchMode ? "[搜索结果] " : "") + status),
                20, height - 48, 0xAAAAAA);
    }

    private static String shortDir(File d) {
        if (d == null) return "";
        String p = d.getAbsolutePath();
        String[] parts = p.split("\\\\");
        if (parts.length <= 2) return p;
        return parts[parts.length - 2] + "\\" + parts[parts.length - 1];
    }

    // ---------------- 输入 ----------------

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (button == 0) {
            int top = listTop();
            int vis = visibleRows();
            int listBottom = top + vis * ROW_H;     // 必须有上界，否则吞掉底部按钮
            int from = Math.min(scroll, Math.max(0, entries.size() - vis));
            if (mx >= 18 && mx <= width - 18
                    && my >= top - 2 && my <= listBottom + 2) {
                int idx = from + (int) ((my - top + 2) / ROW_H);
                if (idx >= 0 && idx < entries.size()) {
                    selected = idx;
                    return true;
                }
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double h, double v) {
        int vis = visibleRows();
        scroll = (int) Math.max(0, Math.min(Math.max(0, entries.size() - vis), scroll - v));
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ENTER
                || keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_KP_ENTER) {
            if (pathField != null && pathField.isFocused()) navigateTo(pathField.getText());
            else confirm();
            return true;
        }
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_UP && selected > 0) {
            selected--;
            scrollTo(selected);
            return true;
        }
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_DOWN && selected < entries.size() - 1) {
            selected++;
            scrollTo(selected);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void close() {
        if (client != null) client.setScreen(parent);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}

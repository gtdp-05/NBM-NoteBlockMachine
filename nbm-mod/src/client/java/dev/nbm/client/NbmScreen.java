package dev.nbm.client;

import dev.nbm.NbmData;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.glfw.GLFW;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

/**
 * 红石音乐机面板
 *
 * 布局：
 *   左  —— 已生成文件列表 + [选择其他音乐]
 *   右  —— 参数（模式 / 加鼓 / 折叠度）+ 尺寸指标 + 材料清单
 *   底  —— [生成] [预览] [放置] [关闭]
 *
 * 关键约束：模式/鼓/折叠是「转换时」决定的，写死在 .nbm 里。
 * 所以改了参数必须重新生成，不能凭空改已生成的文件。
 */
public class NbmScreen extends Screen {

    private static final int PAD = 16;
    private static final int LIST_W = 210;
    private static final int ROW_H = 20;

    private final List<String> files = new ArrayList<>();
    private final Map<String, Meta> metaCache = new HashMap<>();
    private int selected = 0;
    private int scroll = 0;

    // 生成参数
    private int mode = 0;               // 0=U形 1=走廊 2=立体
    private boolean drums = false;
    private int rowLen = 56;
    private String sourcePath = "";     // 用户导入的 .nbs/.mid 路径

    private ButtonWidget modeBtn, drumBtn, genBtn, previewBtn, placeBtn;
    /** 最近一次加载的 .nbs（复制到 config 后的路径），用于「重新转换」 */
    private String lastNbs = "";
    private String status = "";

    public NbmScreen() {
        super(Text.literal("红石音乐机"));
        reload();
    }

    static Path dataDir() {
        return net.fabricmc.loader.api.FabricLoader.getInstance()
                .getConfigDir().resolve("noteblockmusic");
    }

    private void reload() {
        files.clear();
        try (Stream<Path> s = Files.list(dataDir())) {
            s.filter(p -> p.getFileName().toString().endsWith(".nbm"))
                    .map(p -> p.getFileName().toString().replace(".nbm", ""))
                    .sorted().forEach(files::add);
        } catch (Exception ignored) {
        }
        metaCache.clear();
        if (selected >= files.size()) selected = Math.max(0, files.size() - 1);
    }

    private Meta meta() {
        if (files.isEmpty()) return null;
        String n = files.get(selected);
        return metaCache.computeIfAbsent(n, Meta::load);
    }

    @Override
    protected void init() {
        int bottom = height - 34;

        // 加载 .nbs：选完立即复制到配置目录并自动转换，不留中间状态
        addDrawableChild(ButtonWidget.builder(Text.literal("加载 .nbs 文件…"), b -> pickAndLoad())
                .dimensions(PAD, 40, LIST_W, 20).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("重新转换（用当前形状/密度）"),
                        b -> reconvert())
                .dimensions(PAD, 64, LIST_W, 18).build());

        int rx = PAD + LIST_W + 24;
        int rw = width - rx - PAD;

        modeBtn = ButtonWidget.builder(Text.literal(modeLabel()), b -> {
            mode = (mode + 1) % 3;
            b.setMessage(Text.literal(modeLabel()));
        }).dimensions(rx, 40, (rw - 8) / 2, 20).build();
        addDrawableChild(modeBtn);

        drumBtn = ButtonWidget.builder(Text.literal(drumLabel()), b -> {
            drums = !drums;
            b.setMessage(Text.literal(drumLabel()));
        }).dimensions(rx + (rw - 8) / 2 + 8, 40, (rw - 8) / 2, 20).build();
        addDrawableChild(drumBtn);

        int bw = (rw - 16) / 3;
        addDrawableChild(ButtonWidget.builder(Text.literal("密度 −"), b -> {
            rowLen = Math.max(20, rowLen - 8);
            b.setMessage(Text.literal("密度 " + rowLen));
        }).dimensions(rx, 90, bw, 18).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("密度 " + rowLen), b -> {
        }).dimensions(rx + bw + 8, 90, bw, 18).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("密度 ＋"), b -> {
            rowLen = Math.min(300, rowLen + 8);
        }).dimensions(rx + (bw + 8) * 2, 90, bw, 18).build());

        previewBtn = ButtonWidget.builder(Text.literal("试摆"), b -> doPreview())
                .dimensions(rx, height - 62, (rw - 16) / 3, 22).build();
        addDrawableChild(previewBtn);

        placeBtn = ButtonWidget.builder(Text.literal("建造"), b -> doPlace())
                .dimensions(rx + (rw - 16) / 3 + 8, height - 62, (rw - 16) / 3, 22).build();
        addDrawableChild(placeBtn);

        genBtn = ButtonWidget.builder(Text.literal("打开文件夹"), b -> {
            try {
                java.awt.Desktop.getDesktop().open(dataDir().toFile());
            } catch (Exception e) {
                status = "打不开: " + e.getMessage();
            }
        }).dimensions(rx + ((rw - 16) / 3 + 8) * 2, height - 62, (rw - 16) / 3, 22).build();
        addDrawableChild(genBtn);

        addDrawableChild(ButtonWidget.builder(Text.literal("返回"), b -> close())
                .dimensions(width / 2 - 40, bottom + 26, 80, 18).build());
    }

    private static String shortName(String p) {
        if (p == null || p.isBlank()) return "";
        int i = Math.max(p.lastIndexOf('\\'), p.lastIndexOf('/'));
        return i >= 0 ? p.substring(i + 1) : p;
    }

    private String modeLabel() {
        return switch (mode) {
            case 0 -> "形状：U";
            case 1 -> "形状：直线";
            default -> "形状：立体";
        };
    }

    private String drumLabel() {
        return drums ? "鼓：开" : "鼓：关";
    }

    // ---------------- 动作 ----------------

    /** 选文件 -> 复制到配置目录 -> 自动转换 */
    private void pickAndLoad() {
        if (client == null) return;
        // 用游戏内自绘浏览器：AWT 的 FileDialog 在 MC 里抢不到焦点
        client.setScreen(new FileBrowserScreen(this, path -> {
            client.setScreen(this);
            loadPicked(path);
        }));
    }

    /** 浏览器回调：复制进配置目录并立即转换 */
    private void loadPicked(String path) {
        if (path == null || path.isBlank()) return;
        File src = new File(path);
        if (!src.isFile()) {
            status = "文件不存在";
            return;
        }
        if (!src.getName().toLowerCase().endsWith(".nbs")) {
            status = "只支持 .nbs（这个是 " + ext(src.getName()) + "）";
            return;
        }
        File dest = dataDir().resolve(src.getName()).toFile();
        try {
            if (!dest.getAbsoluteFile().equals(src.getAbsoluteFile())) {
                java.nio.file.Files.copy(src.toPath(), dest.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            status = "复制失败: " + e.getMessage();
            return;
        }
        lastNbs = dest.getAbsolutePath();
        NoteBlockMusicClient.setSourcePath(lastNbs);
        doConvert(dest);
    }

    /** 用当前形状/密度/鼓，重新转 lastNbs */
    private void reconvert() {
        if (lastNbs == null || lastNbs.isBlank()) {
            status = "还没加载过 .nbs";
            return;
        }
        File f = new File(lastNbs);
        if (!f.isFile()) {
            status = "源文件不见了: " + f.getName();
            return;
        }
        doConvert(f);
    }

    /** 真正的转换 */
    private void doConvert(File src) {
        final int modeIdx = mode;
        final int rl = rowLen;
        final boolean dr = drums;
        final String srcName = src.getName();

        status = "转换中 " + srcName + " …";
        new Thread(() -> {
            String msg;
            String produced = null;
            try {
                dev.nbm.NbsConverter.Options opt = new dev.nbm.NbsConverter.Options();
                opt.mode = switch (modeIdx) {
                    case 1 -> dev.nbm.Layout.Mode.LINEAR;
                    case 2 -> dev.nbm.Layout.Mode.THREE_D;
                    default -> dev.nbm.Layout.Mode.U;
                };
                opt.rowLen = rl;
                opt.drums = dr;
                opt.maxVoices = dr ? 3 : 2;
                opt.lamp = true;

                dev.nbm.NbsConverter.Result r =
                        dev.nbm.NbsConverter.convert(src, dataDir().toFile(), opt);
                produced = r.file.getName().replace(".nbm", "");
                msg = String.format("✓ %s  %d×%d×%d  %d 音符  %d 方块",
                        produced, r.size[0], r.size[1], r.size[2], r.notes, r.blocks);
            } catch (Throwable e) {
                String d = e.getMessage();
                if (d == null || d.isBlank()) d = e.getClass().getSimpleName();
                msg = "转换失败: " + d;
            }
            final String m = msg;
            final String prod = produced;
            if (client != null) {
                client.execute(() -> {
                    status = m;
                    reload();
                    if (prod != null) {
                        int idx = files.indexOf(prod);
                        if (idx >= 0) {
                            selected = idx;
                            scrollTo(idx);
                        }
                        NoteBlockMusicClient.setDrums(dr);
                        NoteBlockMusicClient.setSourcePath(lastNbs);
                    }
                });
            }
        }, "nbm-convert").start();
    }

    private static String ext(String n) {
        int i = n.lastIndexOf('.');
        return i > 0 ? n.substring(i) : "无扩展名";
    }

    /** 让列表滚到能看见第 idx 行 */
    private void scrollTo(int idx) {
        int top = 88;
        int visible = Math.max(1, (height - top - 46) / ROW_H);
        if (idx < scroll) scroll = idx;
        else if (idx >= scroll + visible) scroll = idx - visible + 1;
        scroll = Math.max(0, Math.min(scroll, Math.max(0, files.size() - visible)));
    }

    private void doPreview() {
        Meta m = meta();
        if (m == null) {
            status = "没有可预览的文件";
            return;
        }
        String f = files.get(selected);
        NoteBlockMusicClient.setName(f);
        NoteBlockMusicClient.setSourcePath(lastNbs);
        NoteBlockMusicClient.setDrums(drums);

        GhostModel.clear();
        GhostModel.load(f, 0, 1200);
        PreviewController.begin(f, m.sx, m.sy, m.sz);
        close();
    }

    private void doPlace() {
        if (files.isEmpty() || client == null || client.player == null) return;
        client.player.networkHandler.sendChatCommand(
                "nbm place \"" + files.get(selected) + "\" 0");
        close();
    }

    // ---------------- 渲染 ----------------

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        super.render(ctx, mouseX, mouseY, delta);
        ctx.drawCenteredTextWithShadow(textRenderer, title, width / 2, 14, 0xFFFFFF);

        drawFileList(ctx);
        int nextY = drawConfigPanel(ctx);
        drawMaterials(ctx, nextY);

        if (!status.isEmpty()) {
            ctx.drawTextWithShadow(textRenderer, Text.literal(status), PAD, height - 26, 0xFFCC66);
        }
    }

    private void drawFileList(DrawContext ctx) {
        ctx.drawTextWithShadow(textRenderer, Text.literal("曲目"), PAD, 26, 0x99AACC);

        int top = 88;
        int visible = Math.max(1, (height - top - 46) / ROW_H);
        int from = Math.min(scroll, Math.max(0, files.size() - visible));
        for (int i = from; i < Math.min(files.size(), from + visible); i++) {
            int y = top + (i - from) * ROW_H;
            boolean sel = i == selected;
            if (sel) ctx.fill(PAD - 4, y - 3, PAD + LIST_W, y + ROW_H - 6, 0x44FFAA00);
            String n = files.get(i);
            if (n.length() > 26) n = n.substring(0, 25) + "…";
            ctx.drawTextWithShadow(textRenderer, Text.literal(n), PAD, y,
                    sel ? 0xFFD080 : 0xAAAAAA);
        }
        if (files.isEmpty()) {
            ctx.drawTextWithShadow(textRenderer, Text.literal("暂无"), PAD, top, 0x777777);
        }
    }

    /** 画右上参数区，返回下一个可用 y（材料区从这里接着排） */
    private int drawConfigPanel(DrawContext ctx) {
        Meta m = meta();
        int rx = PAD + LIST_W + 24;
        int ry = 118;

        if (m == null) {
            ctx.drawTextWithShadow(textRenderer, Text.literal("未选中"),
                    rx, ry, 0x888888);
            return ry + 18;
        }

        ctx.drawTextWithShadow(textRenderer,
                Text.literal("尺寸  " + m.sx + " × " + m.sy + " × " + m.sz),
                rx, ry, 0xDDDDDD);
        ry += 18;

        int reach = m.reach();
        String hint = reach <= 40 ? "✅ 站中心全听到" : (reach <= 48 ? "✅ 勉强" : "❌ 超出范围");
        int color = reach <= 40 ? 0x66FF88 : (reach <= 48 ? 0xFFCC44 : 0xFF6666);
        ctx.drawTextWithShadow(textRenderer,
                Text.literal("最远  " + reach + " 格   " + hint), rx, ry, color);
        ry += 18;

        ctx.drawTextWithShadow(textRenderer,
                Text.literal("站位  东 " + (m.sx / 2) + "、往南 " + (m.sz / 2)),
                rx, ry, 0x88CCFF);
        ry += 18;

        if (height - ry > 96) {
            ctx.drawTextWithShadow(textRenderer,
                    Text.literal("试摆：游戏里右键选点"),
                    rx, ry, 0x88AAFF);
            ry += 18;
        }
        return ry + 4;
    }

    /**
     * 用料清单
     *
     * 难点是窗口高度不定（GUI 缩放 2~4 差很多）。
     * 对策：从参数区实际结束位置开始排；列数按可用宽度算；
     * 竖着放不下就缩小行距，还放不下就截断并标「+N 种」。
     */
    private void drawMaterials(DrawContext ctx, int startY) {
        Meta m = meta();
        if (m == null || m.materials.isEmpty()) return;

        int rx = PAD + LIST_W + 24;
        int rw = width - rx - PAD;
        int bottomLimit = height - 70;          // 底部按钮上沿，别压过去

        int ry = startY;
        if (ry + 16 > bottomLimit) return;      // 连标题都放不下，直接不画

        ctx.drawTextWithShadow(textRenderer, Text.literal("用料"), rx, ry, 0x99AACC);
        ry += 16;

        // 每格：图标 16 + 文字约 34 + 间距 6 = 56，取 62 保守
        int cellW = 62;
        int cols = Math.max(1, rw / cellW);
        int rowsAvail = Math.max(0, (bottomLimit - ry) / 18);
        int capacity = cols * rowsAvail;
        if (capacity <= 0) return;

        int shown = 0;
        int col = 0;
        for (Map.Entry<ItemStack, Integer> e : m.materials.entrySet()) {
            if (shown >= capacity) break;
            int x = rx + (col % cols) * cellW;
            int y = ry + (col / cols) * 18;
            ctx.drawItem(e.getKey(), x, y);
            String n = String.valueOf(e.getValue());
            if (n.length() > 5) n = new java.text.DecimalFormat("0.#k")
                    .format(e.getValue() / 1000.0);
            ctx.drawTextWithShadow(textRenderer, Text.literal("×" + n),
                    x + 18, y + 4, 0xCCCCCC);
            col++;
            shown++;
        }

        // 有截断就提示还剩几种
        int rest = m.materials.size() - shown;
        if (rest > 0) {
            int y = ry + ((shown + cols - 1) / cols) * 18;
            if (y < bottomLimit) {
                ctx.drawTextWithShadow(textRenderer,
                        Text.literal("+" + rest + " 种"), rx, y, 0x888888);
            }
        }
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (button == 0) {
            int top = 88;
            int visible = Math.max(1, (height - top - 46) / ROW_H);
            int from = Math.min(scroll, Math.max(0, files.size() - visible));
            if (mx >= PAD - 4 && mx <= PAD + LIST_W && my >= top - 3) {
                int idx = from + (int) ((my - top + 3) / ROW_H);
                if (idx >= 0 && idx < files.size()) {
                    selected = idx;
                    return true;
                }
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double h, double v) {
        int top = 88;
        int visible = Math.max(1, (height - top - 46) / ROW_H);
        int maxScroll = Math.max(0, files.size() - visible);
        scroll = (int) Math.max(0, Math.min(maxScroll, scroll - v));
        return true;
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    // ---------------- 元信息 + 材料统计 ----------------

    private record Meta(int sx, int sy, int sz, int blocks, int notes,
                        Map<ItemStack, Integer> materials) {

        static Meta load(String name) {
            File f = dataDir().resolve(name + ".nbm").toFile();
            try {
                NbmData d = NbmData.load(f);
                Map<String, Integer> raw = new LinkedHashMap<>();
                for (String s : d.palette) {
                    String key = classify(s);
                    raw.merge(key, 1, Integer::sum);
                }
                // 真正的数量要按 data 统计，palette 只是去重后的种类
                Map<String, Integer> count = new LinkedHashMap<>();
                for (int i = 3; i < d.data.length; i += 4) {
                    int idx = d.data[i];
                    if (idx < 0 || idx >= d.palette.length) continue;
                    count.merge(classify(d.palette[idx]), 1, Integer::sum);
                }
                Map<ItemStack, Integer> mats = new LinkedHashMap<>();
                for (Map.Entry<String, Integer> e : count.entrySet()) {
                    ItemStack icon = iconFor(e.getKey());
                    if (icon != null) mats.put(icon, e.getValue());
                }
                return new Meta(d.sx, d.sy, d.sz, d.blockCount(),
                        count.getOrDefault("note", 0), mats);
            } catch (Exception e) {
                return new Meta(0, 0, 0, 0, 0, Map.of());
            }
        }

        static String classify(String state) {
            if (state.startsWith("minecraft:note_block")) return "note";
            if (state.startsWith("minecraft:repeater")) return "repeater";
            if (state.equals("minecraft:redstone_wire")) return "redstone";
            if (state.startsWith("minecraft:redstone_lamp")) return "lamp";
            if (state.startsWith("minecraft:lever")) return "lever";
            if (state.equals("minecraft:stone") || state.equals("minecraft:smooth_stone"))
                return "stone";
            return "other";
        }

        static ItemStack iconFor(String kind) {
            return switch (kind) {
                case "note" -> new ItemStack(Items.NOTE_BLOCK);
                case "repeater" -> new ItemStack(Items.REPEATER);
                case "redstone" -> new ItemStack(Items.REDSTONE);
                case "lamp" -> new ItemStack(Items.REDSTONE_LAMP);
                case "lever" -> new ItemStack(Items.LEVER);
                case "stone" -> new ItemStack(Items.STONE);
                default -> new ItemStack(Items.DIRT);
            };
        }

        int reach() {
            double dx = sx / 2.0, dz = sz / 2.0;
            return (int) Math.round(Math.sqrt(dx * dx + dz * dz));
        }
    }
}

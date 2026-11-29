package dev.nbm.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 游戏内预览控制器
 *
 * 流程：
 *   1. PICK_ORIGIN  右键点一个方块 -> 定为起点
 *   2. PICK_DIR     右键相邻方块   -> 定朝向
 *   3. ADJUST       方向键调整参数，↓ 确认放置
 *
 * 按键：
 *   ↑        在「旋转 / 折叠」之间切换当前调整项
 *   ← / →    调整当前项（旋转 ±90°，折叠 ±8）
 *   ↓        确认放置
 *   Esc      取消
 */
public final class PreviewController {

    public enum Stage { NONE, PICK_ORIGIN, PICK_DIR, ADJUST }

    private static Stage stage = Stage.NONE;
    private static String file = "";
    private static BlockPos origin = BlockPos.ORIGIN;
    private static BlockPos picked = null;   // 右键点中的那个方块（用来标色）
    private static int rotation = 0;
    private static int rowLen = 56;
    private static int optIndex = 0;          // 0=旋转 1=折叠
    private static int sx = 1, sy = 1, sz = 1;
    private static boolean busy = false;
    private static String status = "";

    public static Stage stage() {
        return stage;
    }

    public static String file() {
        return file;
    }

    public static BlockPos origin() {
        return origin;
    }

    public static BlockPos picked() {
        return picked;
    }

    public static int rotation() {
        return rotation;
    }

    public static boolean busy() {
        return busy;
    }

    // ---------------- 流程控制 ----------------

    public static void begin(String name, int sizeX, int sizeY, int sizeZ) {
        file = name;
        sx = sizeX;
        sy = sizeY;
        sz = sizeZ;
        rotation = 0;
        optIndex = 0;
        stage = Stage.PICK_ORIGIN;
        status = "";
    }

    public static void cancel() {
        stage = Stage.NONE;
        busy = false;
        status = "";
        GhostModel.clear();
        picked = null;
        NoteBlockMusicClient.deactivate();
    }

    /** 右键方块：前两步用来定位，调整阶段放行 */
    public static boolean onUseBlock(BlockPos pos) {
        if (stage == Stage.PICK_ORIGIN) {
            // 机器压在选中的方块「上方」，不覆盖它本身
            picked = pos;
            origin = pos.up();
            stage = Stage.PICK_DIR;
            status = "起点已定，右键相邻方块确定朝向";
            return true;
        }
        if (stage == Stage.PICK_DIR) {
            int dx = pos.getX() - origin.getX();
            int dz = pos.getZ() - origin.getZ();
            if (Math.abs(dx) >= Math.abs(dz)) {
                rotation = dx >= 0 ? 0 : 2;       // +X / -X
            } else {
                rotation = dz >= 0 ? 1 : 3;       // +Z / -Z
            }
            stage = Stage.ADJUST;
            status = "方向 " + dirLabel() + "，用方向键调整";
            reloadGhost();
            return true;
        }
        return false;
    }

    private static String dirShort() {
        return switch (rotation & 3) {
            case 1 -> "南";
            case 2 -> "西";
            case 3 -> "北";
            default -> "东";
        };
    }

    private static String dirLabel() {
        return switch (rotation & 3) {
            case 1 -> "南 (+Z)";
            case 2 -> "西 (-X)";
            case 3 -> "北 (-Z)";
            default -> "东 (+X)";
        };
    }

    /** 方向键处理 */
    public static void onKey(int key) {
        if (stage != Stage.ADJUST) return;
        switch (key) {
            case org.lwjgl.glfw.GLFW.GLFW_KEY_UP -> optIndex = 1 - optIndex;
            case org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT -> adjust(-1);
            case org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT -> adjust(1);
            case org.lwjgl.glfw.GLFW.GLFW_KEY_DOWN -> confirm();
            default -> {
            }
        }
    }

    private static void adjust(int dir) {
        if (optIndex == 0) {
            rotation = ((rotation + dir) % 4 + 4) % 4;
            reloadGhost();
        } else {
            int nr = Math.max(20, Math.min(300, rowLen + dir * 8));
            if (nr != rowLen) {
                rowLen = nr;
                regenerate();
            }
        }
    }

    private static void confirm() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null) return;
        // 文件名统一加引号：万一有带空格的旧文件也能正常解析
        mc.player.networkHandler.sendChatCommand(String.format(
                "nbm place \"%s\" %d %d %d %d",
                file, rotation, origin.getX(), origin.getY(), origin.getZ()));
        cancel();   // 放置后立刻清掉预览框
        mc.player.sendMessage(Text.literal("已放置，预览关闭"), true);
    }

    /** 只重算几何（旋转），不用重新生成文件 */
    private static void reloadGhost() {
        GhostModel.load(file, rotation, 1200);
        if (rotation % 2 == 0) {
            NoteBlockMusicClient.setSize(sx, sy, sz, origin);
        } else {
            NoteBlockMusicClient.setSize(sz, sy, sx, origin);
        }
    }

    /** 折叠度变了，必须让 Python 重新生成 */
    private static void regenerate() {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null) return;
        busy = true;
        status = "重新生成中（密度 " + rowLen + "）…";

        final String path = NoteBlockMusicClient.sourcePath();
        if (path == null || path.isBlank()) {
            status = "没有源文件";
            busy = false;
            return;
        }
        final File src = new File(path);
        if (!src.isFile()) {
            status = "源文件不存在";
            busy = false;
            return;
        }
        final int rl = rowLen;
        final String outName = file;

        new Thread(() -> {
            try {
                dev.nbm.NbsConverter.Options opt = new dev.nbm.NbsConverter.Options();
                opt.mode = dev.nbm.Layout.Mode.U;
                opt.rowLen = rl;
                opt.drums = NoteBlockMusicClient.drumsOn();
                opt.maxVoices = opt.drums ? 3 : 2;
                opt.name = outName;
                dev.nbm.NbsConverter.Result r =
                        dev.nbm.NbsConverter.convert(src,
                        NoteBlockMusicClient.dataDir().toFile(), opt);
                busy = false;
                status = String.format("已重生成 %d×%d×%d", r.size[0], r.size[1], r.size[2]);
                reloadGhost();
            } catch (Exception e) {
                busy = false;
                status = "生成失败: " + e.getMessage();
            }
        }, "nbm-regen-local").start();
    }

    // ---------------- HUD ----------------

    public static void renderHud(net.minecraft.client.gui.DrawContext ctx) {
        if (stage == Stage.NONE) return;

        MinecraftClient mc = MinecraftClient.getInstance();
        int sw = ctx.getScaledWindowWidth();
        int w = 186;
        int x = sw - w - 8;
        int y = 44;

        int lines = stage == Stage.ADJUST ? 12 : 4;
        ctx.fill(x, y, x + w, y + lines * 12 + 16, 0xB0000000);
        ctx.drawBorder(x, y, w, lines * 12 + 16, 0x66AADDFF);

        int ty = y + 6;
        switch (stage) {
            case PICK_ORIGIN -> {
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal("右键  选起点"), x + 6, ty, 0xFFD080);
                ty += 12;
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal("      机器压在它上面"), x + 6, ty, 0xCCCCCC);
                ty += 12;
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal("Esc 退出"), x + 6, ty, 0x888888);
            }
            case PICK_DIR -> {
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal("右键相邻格  定朝向"), x + 6, ty, 0xFFD080);
                ty += 12;
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal("      红色条指向哪边"), x + 6, ty, 0xCCCCCC);
                ty += 12;
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal("起点 " + origin.getX() + ", " + origin.getZ()),
                        x + 6, ty, 0x88CCFF);
            }
            default -> {
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal("↑  换项"), x + 6, ty, 0xAAAAAA);
                ty += 11;
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal("←→ 增减"), x + 6, ty, 0xAAAAAA);
                ty += 11;
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal("↓  建造"), x + 6, ty, 0x66FF88);
                ty += 14;

                boolean rSel = optIndex == 0;
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal((rSel ? "▸ " : "   ") + "朝向  " + dirShort() + " " + (rotation * 90) + "°"),
                        x + 6, ty, rSel ? 0xFFD080 : 0x999999);
                ty += 12;

                boolean fSel = optIndex == 1;
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal((fSel ? "▸ " : "   ") + "密度  " + rowLen),
                        x + 6, ty, fSel ? 0xFFD080 : 0x999999);
                ty += 12;

                int sX = (rotation % 2 == 0) ? sx : sz;
                int sZ = (rotation % 2 == 0) ? sz : sx;
                double reach = Math.sqrt((sX / 2.0) * (sX / 2.0) + (sZ / 2.0) * (sZ / 2.0));
                String hint = reach <= 40 ? "✅" : (reach <= 48 ? "⚠" : "❌");
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal("尺寸 " + sX + "×" + sy + "×" + sZ),
                        x + 6, ty, 0xCCCCCC);
                ty += 11;
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal("最远 " + (int) Math.round(reach) + " 格 " + hint),
                        x + 6, ty, reach <= 40 ? 0x66FF88 : (reach <= 48 ? 0xFFCC44 : 0xFF6666));
                ty += 11;
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal("渲染 " + GhostModel.lastDrawn + " / "
                                + GhostModel.shell()),
                        x + 6, ty, 0x8888AA);
                ty += 11;
                String fn = GhostModel.loadedName();
                if (fn.length() > 20) fn = fn.substring(0, 19) + "…";
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal("文件 " + fn), x + 6, ty, 0x7777AA);
                ty += 11;
                ctx.drawTextWithShadow(mc.textRenderer,
                        Text.literal("原始 " + GhostModel.loadedSize()),
                        x + 6, ty, 0x7777AA);
            }
        }

        if (busy) {
            ctx.drawTextWithShadow(mc.textRenderer,
                    Text.literal("⏳ " + status), x + 6, y + lines * 12 + 4, 0xFFAA00);
        } else if (!status.isEmpty()) {
            ctx.drawTextWithShadow(mc.textRenderer,
                    Text.literal(status), x + 6, y + lines * 12 + 4, 0x88CCFF);
        }
    }

    private PreviewController() {
    }
}

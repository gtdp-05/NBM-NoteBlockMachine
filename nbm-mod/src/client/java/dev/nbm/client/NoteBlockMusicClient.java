package dev.nbm.client;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.nbm.NbmData;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.math.BlockPos;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * 客户端入口：预览渲染 + 游戏内交互
 *
 * 预览走 PreviewController 的三步状态机（选起点 → 选方向 → 调参放置），
 * 这里只负责把渲染、按键、右键接进去。
 */
public class NoteBlockMusicClient implements ClientModInitializer {

    // 渲染用的状态（由 PreviewController 或 /nbmp 命令更新）
    private static volatile boolean active = false;
    private static volatile String name = "";
    private static volatile BlockPos origin = BlockPos.ORIGIN;
    private static volatile int sizeX = 1, sizeY = 1, sizeZ = 1;

    private static String sourcePath = "";
    private static boolean drumsOn = false;

    public static KeyBinding keyOpen;

    static Path dataDir() {
        return FabricLoader.getInstance().getConfigDir().resolve("noteblockmusic");
    }

    public static String sourcePath() {
        return sourcePath;
    }

    public static void setSourcePath(String p) {
        sourcePath = p;
    }

    public static boolean drumsOn() {
        return drumsOn;
    }

    public static void setDrums(boolean b) {
        drumsOn = b;
    }

    public static List<String> listFiles() {
        List<String> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(dataDir())) {
            s.filter(p -> p.getFileName().toString().endsWith(".nbm"))
                    .map(p -> p.getFileName().toString().replace(".nbm", ""))
                    .sorted().forEach(out::add);
        } catch (Exception ignored) {
        }
        return out;
    }

    /** PreviewController 调整尺寸后同步给渲染 */
    public static void setSize(int sx, int sy, int sz, BlockPos o) {
        sizeX = sx;
        sizeY = sy;
        sizeZ = sz;
        origin = o;
        active = true;
    }

    public static void setName(String n) {
        name = n;
    }

    public static void deactivate() {
        active = false;
    }

    @Override
    public void onInitializeClient() {
        // 首次启动释放内置示例曲目
        SampleInstaller.install();

        ClientCommandRegistrationCallback.EVENT.register(
                (dispatcher, registry) -> dispatcher.register(buildCommand()));

        keyOpen = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.nbm.open", InputUtil.Type.KEYSYM,
                org.lwjgl.glfw.GLFW.GLFW_KEY_N, "category.nbm"));

        // 右键：选起点 / 选方向
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (!world.isClient() || PreviewController.stage() == PreviewController.Stage.NONE) {
                return ActionResult.PASS;
            }
            if (PreviewController.onUseBlock(hit.getBlockPos())) {
                return ActionResult.SUCCESS;
            }
            return ActionResult.PASS;
        });

        // HUD 提示
        HudRenderCallback.EVENT.register((ctx, tickDelta) ->
                PreviewController.renderHud(ctx));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (keyOpen.wasPressed()) {
                mc.setScreen(new NbmScreen());
            }
            if (mc.currentScreen == null) {
                // 方向键交给 PreviewController
                handleArrow(mc, org.lwjgl.glfw.GLFW.GLFW_KEY_UP,
                        InputUtil.GLFW_KEY_UP);
                handleArrow(mc, org.lwjgl.glfw.GLFW.GLFW_KEY_LEFT,
                        InputUtil.GLFW_KEY_LEFT);
                handleArrow(mc, org.lwjgl.glfw.GLFW.GLFW_KEY_RIGHT,
                        InputUtil.GLFW_KEY_RIGHT);
                handleArrow(mc, org.lwjgl.glfw.GLFW.GLFW_KEY_DOWN,
                        InputUtil.GLFW_KEY_DOWN);
                if (org.lwjgl.glfw.GLFW.glfwGetKey(mc.getWindow().getHandle(),
                        org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) == org.lwjgl.glfw.GLFW.GLFW_PRESS
                        && PreviewController.stage() != PreviewController.Stage.NONE) {
                    PreviewController.cancel();
                    active = false;
                }
            }
        });

        // 线框在这个阶段已验证可显示；方块模型在里面再单独 try-catch
        WorldRenderEvents.LAST.register(this::renderPreview);
    }

    /** 用 GLFW 轮询方向键（避免再注册一堆 KeyBinding） */
    private static void handleArrow(MinecraftClient mc, int glfwKey, int inputKey) {
        long win = mc.getWindow().getHandle();
        boolean down = org.lwjgl.glfw.GLFW.glfwGetKey(win, glfwKey)
                == org.lwjgl.glfw.GLFW.GLFW_PRESS;
        boolean was = ARROW_STATE.getOrDefault(glfwKey, false);
        if (down && !was) {
            PreviewController.onKey(glfwKey);
        }
        ARROW_STATE.put(glfwKey, down);
    }

    private static final java.util.Map<Integer, Boolean> ARROW_STATE = new java.util.HashMap<>();

    // ---------------- 渲染 ----------------

    private void renderPreview(net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext ctx) {
        if (!active) return;
        var consumers = ctx.consumers();
        var matrices = ctx.matrixStack();
        if (consumers == null || matrices == null) return;

        var cam = ctx.camera().getPos();
        var vc = consumers.getBuffer(RenderLayer.getLines());

        double x0 = origin.getX(), y0 = origin.getY(), z0 = origin.getZ();
        double x1 = x0 + sizeX, y1 = y0 + sizeY, z1 = z0 + sizeZ;

        // ---- 1. 线框（优先保证这部分一定画出来）----
        matrices.push();
        try {
            matrices.translate(-cam.x, -cam.y, -cam.z);

            box(matrices, vc, x0, y0, z0, x1, y1, z1, 0.15f, 0.85f, 1.0f, 0.55f);

            // 右键选中的那一格：亮青色，和黄色原点框区分开
            BlockPos pk = PreviewController.picked();
            if (pk != null) {
                double px0 = pk.getX(), py0 = pk.getY(), pz0 = pk.getZ();
                for (int i = 0; i < 3; i++) {
                    double e = 0.05 * i;
                    float a = 1.0f - 0.25f * i;
                    box(matrices, vc, px0 - e, py0 - e, pz0 - e,
                            px0 + 1 + e, py0 + 1 + e, pz0 + 1 + e,
                            0.3f, 1.0f, 1.0f, a);
                }
            }

            // 起点方块：三层高亮（就是拉杆所在那一格）
            for (int i = 0; i < 3; i++) {
                double e = 0.06 * i;
                float a = 1.0f - 0.28f * i;
                box(matrices, vc, x0 - e, y0 - e, z0 - e,
                        x0 + 1 + e, y0 + 1 + e, z0 + 1 + e,
                        1.0f, 0.85f, 0.1f, a);
            }

            // 朝向条
            double ax = x0 + Math.min(4, sizeX);
            box(matrices, vc, x0 + 0.4, y0 + 0.4, z0 + 0.4,
                    ax, y0 + 0.6, z0 + 0.6, 1.0f, 0.3f, 0.3f, 1.0f);
        } finally {
            matrices.pop();
        }

        // ---- 2. 方块模型（独立，失败不影响线框）----
        try {
            GhostModel.render(matrices, consumers, cam, origin, 0xF000F0);
        } catch (Throwable ignored) {
        }
    }

    private static void box(MatrixStack matrices, VertexConsumer vc,
                            double x0, double y0, double z0,
                            double x1, double y1, double z1,
                            float r, float g, float b, float a) {
        MatrixStack.Entry e = matrices.peek();
        double[][] p = {
                {x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}, {x0, y0, z1},
                {x0, y1, z0}, {x1, y1, z0}, {x1, y1, z1}, {x0, y1, z1},
        };
        int[][] edges = {
                {0, 1}, {1, 2}, {2, 3}, {3, 0},
                {4, 5}, {5, 6}, {6, 7}, {7, 4},
                {0, 4}, {1, 5}, {2, 6}, {3, 7},
        };
        for (int[] ed : edges) {
            double[] a1 = p[ed[0]], a2 = p[ed[1]];
            vc.vertex(e, (float) a1[0], (float) a1[1], (float) a1[2])
                    .color(r, g, b, a).normal(e, 0f, 1f, 0f);
            vc.vertex(e, (float) a2[0], (float) a2[1], (float) a2[2])
                    .color(r, g, b, a).normal(e, 0f, 1f, 0f);
        }
    }

    // ---------------- 命令 ----------------

    private static LiteralArgumentBuilder<FabricClientCommandSource> buildCommand() {
        LiteralArgumentBuilder<FabricClientCommandSource> root =
                ClientCommandManager.literal("nbmp");

        root.then(ClientCommandManager.literal("off").executes(ctx -> {
            PreviewController.cancel();
            deactivate();
            ctx.getSource().sendFeedback(Text.literal("预览已关闭"));
            return 1;
        }));

        var rotArg = ClientCommandManager.argument("rot", IntegerArgumentType.integer(0, 3))
                .executes(ctx -> preview(ctx.getSource(),
                        StringArgumentType.getString(ctx, "file"),
                        IntegerArgumentType.getInteger(ctx, "rot")));

        var fileArg = ClientCommandManager.argument("file", StringArgumentType.word())
                .suggests((ctx, b) -> {
                    listFiles().forEach(b::suggest);
                    return b.buildFuture();
                })
                .executes(ctx -> preview(ctx.getSource(),
                        StringArgumentType.getString(ctx, "file"), 0))
                .then(rotArg);

        root.then(fileArg);
        return root;
    }

    /** 命令直接预览：省掉选点，用玩家脚下当起点 */
    private static int preview(FabricClientCommandSource src, String file, int rot) {
        File f = dataDir().resolve(file.endsWith(".nbm") ? file : file + ".nbm").toFile();
        if (!f.isFile()) {
            src.sendError(Text.literal("找不到文件: " + f.getAbsolutePath()));
            return 0;
        }
        try {
            NbmData d = NbmData.load(f);
            String clean = file.replace(".nbm", "");
            setName(clean);
            PreviewController.begin(clean, d.sx, d.sy, d.sz);
            GhostModel.load(clean, rot, 1200);
            src.sendFeedback(Text.literal(String.format(
                    "%s  %d×%d×%d\n右键点方块选起点，再右键相邻方块定方向；方向键调参，↓ 放置",
                    d.name, d.sx, d.sy, d.sz)));
            return 1;
        } catch (Exception e) {
            src.sendError(Text.literal("读取失败: " + e.getMessage()));
            return 0;
        }
    }
}

package dev.nbm.client;

import dev.nbm.NbmData;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.OverlayTexture;
import net.minecraft.client.render.VertexConsumerProvider;
import net.minecraft.client.render.model.json.ModelTransformationMode;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.RotationAxis;

import java.io.File;
import java.util.*;

/**
 * 幽灵预览的方块模型
 *
 * 渲染方式：ItemRenderer 渲染方块物品模型。
 * 之前用 BlockRenderManager.renderBlockAsEntity 在 LAST / AFTER_TRANSLUCENT
 * 两个阶段都画不出来（buffer 已被 flush），换成物品渲染这条标准路径。
 *
 * 性能：只渲染「外壳」——6 个邻居里至少有一面朝空气的方块。
 * 典型机器 3 万方块，外壳只剩 20~30%。
 */
public final class GhostModel {

    public record Cell(int dx, int dy, int dz, ItemStack stack) {
    }

    private static final List<Cell> CELLS = new ArrayList<>();
    private static final Map<String, ItemStack> STACK_CACHE = new HashMap<>();
    private static int totalBlocks = 0;
    private static int shellBlocks = 0;
    public static volatile int lastDrawn = 0;
    /** 元件层在文件坐标里的 y；渲染时要减掉，才能和实际放置对齐 */
    private static int noteY = 0;
    private static String loadedName = "";
    private static int loadedX = 0, loadedZ = 0;

    public static List<Cell> cells() {
        return CELLS;
    }

    public static int total() {
        return totalBlocks;
    }

    public static String loadedName() {
        return loadedName;
    }

    public static String loadedSize() {
        return loadedX + " x " + loadedZ;
    }

    public static int shell() {
        return shellBlocks;
    }

    public static void clear() {
        CELLS.clear();
        STACK_CACHE.clear();
        totalBlocks = 0;
        shellBlocks = 0;
        lastDrawn = 0;
        loadedName = "";
    }

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x1FFFFF) << 42)
                | ((long) (y & 0x1FFFFF) << 21)
                | (z & 0x1FFFFF);
    }

    public static void load(String file, int rotation, int maxCells) {
        clear();
        File f = NoteBlockMusicClient.dataDir().resolve(file + ".nbm").toFile();
        NbmData d;
        try {
            d = NbmData.load(f);
        } catch (Exception e) {
            return;
        }
        totalBlocks = d.blockCount();
        noteY = d.noteY;            // 关键：放置时 mod 会把 y 减去这个值
        loadedName = file;
        loadedX = d.sx;
        loadedZ = d.sz;

        Map<Long, Integer> occupied = new HashMap<>(totalBlocks * 2);
        for (int i = 0; i < d.data.length; i += 4) {
            int x = d.data[i], y = d.data[i + 1], z = d.data[i + 2], idx = d.data[i + 3];
            if (idx < 0 || idx >= d.palette.length) continue;
            occupied.put(key(x, y, z), idx);
        }

        List<Cell> shell = new ArrayList<>();
        for (Map.Entry<Long, Integer> e : occupied.entrySet()) {
            long k = e.getKey();
            int x = (int) ((k >> 42) & 0x1FFFFF);
            int y = (int) ((k >> 21) & 0x1FFFFF);
            int z = (int) (k & 0x1FFFFF);
            if (x >= 0x100000) x -= 0x200000;
            if (y >= 0x100000) y -= 0x200000;
            if (z >= 0x100000) z -= 0x200000;

            boolean exposed = false;
            for (Direction dir : Direction.values()) {
                if (!occupied.containsKey(
                        key(x + dir.getOffsetX(), y + dir.getOffsetY(), z + dir.getOffsetZ()))) {
                    exposed = true;
                    break;
                }
            }
            if (!exposed) continue;

            ItemStack st = stackOf(d.palette[e.getValue()]);
            if (st == null || st.isEmpty()) continue;
            int[] rc = rotate(x, z, d.sx, d.sz, rotation);
            shell.add(new Cell(rc[0], y, rc[1], st));
        }
        shellBlocks = shell.size();

        int step = Math.max(1, shell.size() / Math.max(1, maxCells));
        for (int i = 0; i < shell.size(); i += step) {
            CELLS.add(shell.get(i));
        }
    }

    private static int[] rotate(int x, int z, int sx, int sz, int rotation) {
        return switch (rotation & 3) {
            case 1 -> new int[]{sz - 1 - z, x};
            case 2 -> new int[]{sx - 1 - x, sz - 1 - z};
            case 3 -> new int[]{z, sx - 1 - x};
            default -> new int[]{x, z};
        };
    }

    /** blockstate 字符串 -> 对应的方块物品 */
    private static ItemStack stackOf(String stateKey) {
        ItemStack cached = STACK_CACHE.get(stateKey);
        if (cached != null) return cached;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null) return ItemStack.EMPTY;
        try {
            var blocks = mc.world.getRegistryManager()
                    .getWrapperOrThrow(net.minecraft.registry.RegistryKeys.BLOCK);
            BlockState st = net.minecraft.command.argument.BlockArgumentParser
                    .block(blocks, stateKey, false).blockState();
            ItemStack stack = new ItemStack(st.getBlock().asItem());
            STACK_CACHE.put(stateKey, stack);
            return stack;
        } catch (Exception e) {
            return ItemStack.EMPTY;
        }
    }

    /**
     * 渲染所有幽灵方块（用物品模型，任意渲染阶段都能画）
     */
    /**
     * 渲染所有幽灵方块
     *
     * 用 MinecraftClient 的 entity vertex consumers（Immediate），
     * 渲染完手动 draw() 强制提交 —— 不依赖事件阶段是否已经 flush。
     */
    /**
     * 渲染所有幽灵方块。调用方负责 try-catch，这里再兜一层，
     * 保证任何异常都不会冒泡到线框渲染。
     */
    public static void render(MatrixStack matrices,
                              net.minecraft.client.render.VertexConsumerProvider consumers,
                              net.minecraft.util.math.Vec3d cam,
                              BlockPos origin, int light) {
        lastDrawn = 0;
        try {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (mc.world == null || CELLS.isEmpty() || consumers == null) return;

            var ir = mc.getItemRenderer();
            int overlay = OverlayTexture.DEFAULT_UV;
            int drawn = 0;

            matrices.push();
            matrices.translate(-cam.x, -cam.y, -cam.z);
            try {
                for (Cell c : CELLS) {
                    double wx = origin.getX() + c.dx() + 0.5;
                    // 减掉 noteY：和 NbmData.entries 放置时的 y 偏移保持一致
                    double wy = origin.getY() + c.dy() - noteY + 0.5;
                    double wz = origin.getZ() + c.dz() + 0.5;
                    double dx = wx - cam.x, dy = wy - cam.y, dz = wz - cam.z;
                    if (dx * dx + dy * dy + dz * dz > 160 * 160) continue;

                    matrices.push();
                    try {
                        matrices.translate(wx, wy, wz);
                        ir.renderItem(c.stack(), ModelTransformationMode.NONE,
                                light, overlay, matrices, consumers, mc.world, 0);
                    } catch (Exception ignored) {
                    } finally {
                        matrices.pop();
                    }
                    if (++drawn > 2500) break;
                }
            } finally {
                matrices.pop();
            }
            lastDrawn = drawn;
        } catch (Exception ignored) {
        }
    }

    private GhostModel() {
    }
}

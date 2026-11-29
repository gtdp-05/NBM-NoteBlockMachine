package dev.nbm;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 布局引擎（layout.py 的 Java 移植）
 *
 * 把一个「时间轴」铺成红石电路：
 *   - 每个时间点占一格，沿 +X 排列
 *   - 中继器负责延迟（1 档 = 0.1 秒 = 1 个红石 tick）
 *   - 音符盒 / 导体方块负责发声
 *   - 折返用红石粉（0 延迟），只有超过 12 格才补中继器
 *
 * 三种形状：
 *   LINEAR  一条直线，长度 = 时间轴长度
 *   U       同层蛇形折返，站中间不动就能听全
 *   3D      层间红石楼梯，占地最小（实测断链，保留但不推荐）
 */
public final class Layout {

    // ---------------- 音色表 ----------------

    /** 音色 -> 底下方块 */
    public static final Map<String, String> INSTRUMENT_BLOCK = Map.ofEntries(
            Map.entry("harp", "minecraft:dirt"),
            Map.entry("bass", "minecraft:oak_planks"),
            Map.entry("basedrum", "minecraft:stone"),
            Map.entry("snare", "minecraft:sand"),
            Map.entry("hat", "minecraft:glass"),
            Map.entry("guitar", "minecraft:white_wool"),
            Map.entry("flute", "minecraft:clay"),
            Map.entry("bell", "minecraft:gold_block"),
            Map.entry("chime", "minecraft:packed_ice"),
            Map.entry("xylophone", "minecraft:bone_block"),
            Map.entry("iron_xylophone", "minecraft:iron_block"),
            Map.entry("cow_bell", "minecraft:soul_sand"),
            Map.entry("didgeridoo", "minecraft:pumpkin"),
            Map.entry("bit", "minecraft:emerald_block"),
            Map.entry("banjo", "minecraft:hay_block"),
            Map.entry("pling", "minecraft:glowstone"));

    /** 每种音色的 note 0 对应哪个 MIDI */
    public static final Map<String, Integer> INSTRUMENT_BASE = Map.ofEntries(
            Map.entry("harp", 54), Map.entry("pling", 54),
            Map.entry("iron_xylophone", 54), Map.entry("cow_bell", 54),
            Map.entry("bit", 54), Map.entry("banjo", 54),
            Map.entry("basedrum", 54), Map.entry("snare", 54), Map.entry("hat", 54),
            Map.entry("bass", 30), Map.entry("didgeridoo", 30),
            Map.entry("guitar", 42),
            Map.entry("flute", 66),
            Map.entry("bell", 78), Map.entry("chime", 78), Map.entry("xylophone", 78));

    public static final String CONDUCTOR = "minecraft:smooth_stone";
    public static final String CONDUCTOR_LAMP = "minecraft:redstone_lamp[lit=false]";
    public static final String CONDUCTOR_WIRE = "minecraft:redstone_wire";
    public static final String SUPPORT = "minecraft:stone";

    /** 中继器 facing = 背对输出方向 */
    public static final String FACING_EAST_OUT = "west";
    public static final String FACING_WEST_OUT = "east";
    public static final String FACING_SOUTH_OUT = "north";
    public static final String FACING_NORTH_OUT = "south";

    public enum Mode { LINEAR, U, THREE_D }

    // ---------------- 时间轴单元 ----------------

    public sealed interface Cell permits Rep, NoteCell, Chord {
    }

    public record Rep(int delay) implements Cell {
    }

    public record NoteCell(int midi, String instrument, int slot) implements Cell {
    }

    public record Chord(List<NoteCell> notes) implements Cell {
    }

    // ---------------- 基础换算 ----------------

    public static int base(String instrument) {
        return INSTRUMENT_BASE.getOrDefault(instrument, 54);
    }

    /** MIDI -> 音符盒 note 值（0~24）；超出范围返回 -1 */
    public static int midiToNote(int midi, String instrument) {
        int n = midi - base(instrument);
        return (n >= 0 && n <= 24) ? n : -1;
    }

    public static boolean inRange(int midi, String instrument) {
        int n = midi - base(instrument);
        return n >= 0 && n <= 24;
    }

    // ---------------- 落子 ----------------

    /** 坐标用 long 打包，省内存 */
    private static long pos(int x, int y, int z) {
        return ((long) (x & 0x1FFFFF) << 42)
                | ((long) (y & 0x1FFFFF) << 21)
                | (z & 0x1FFFFF);
    }

    public static int px(long k) {
        int v = (int) ((k >> 42) & 0x1FFFFF);
        return v >= 0x100000 ? v - 0x200000 : v;
    }

    public static int py(long k) {
        int v = (int) ((k >> 21) & 0x1FFFFF);
        return v >= 0x100000 ? v - 0x200000 : v;
    }

    public static int pz(long k) {
        int v = (int) (k & 0x1FFFFF);
        return v >= 0x100000 ? v - 0x200000 : v;
    }

    public static String noteBlock(int midi, String inst) {
        int n = midiToNote(midi, inst);
        if (n < 0) n = Math.max(0, Math.min(24, n));
        return "minecraft:note_block[instrument=" + inst + ",note=" + n + ",powered=false]";
    }

    public static String repeater(int delay, String facing) {
        return "minecraft:repeater[delay=" + delay + ",facing=" + facing + ",locked=false]";
    }

    /**
     * 单个单元落子
     *
     * @param y 元件层高度
     */
    private static void emit(Map<Long, String> blocks, int x, int y, int z,
                             Cell cell, String facing, boolean lamp) {
        if (cell instanceof Rep r) {
            blocks.put(pos(x, y, z), repeater(r.delay(), facing));
            blocks.put(pos(x, y - 1, z), SUPPORT);
            return;
        }

        List<NoteCell> notes;
        if (cell instanceof NoteCell n) {
            notes = List.of(n);
        } else if (cell instanceof Chord c) {
            notes = c.notes();
        } else {
            return;
        }

        // 导体在中间，音符盒挂两侧 + 正上方
        blocks.put(pos(x, y, z), lamp ? CONDUCTOR_LAMP : CONDUCTOR);
        blocks.put(pos(x, y - 1, z), SUPPORT);

        java.util.Set<Integer> seen = new java.util.HashSet<>();
        for (NoteCell n : notes) {
            if (seen.contains(n.slot()) || n.slot() < 0 || n.slot() > 2) continue;
            seen.add(n.slot());
            if (n.slot() == 2) {
                // 导体正上方：音色 = 导体材质（石头 = basedrum）
                if (!"basedrum".equals(n.instrument())) continue;
                blocks.put(pos(x, y + 1, z), noteBlock(n.midi(), n.instrument()));
                continue;
            }
            int nz = n.slot() == 0 ? z - 1 : z + 1;
            blocks.put(pos(x, y, nz), noteBlock(n.midi(), n.instrument()));
            blocks.put(pos(x, y - 1, nz),
                    INSTRUMENT_BLOCK.getOrDefault(n.instrument(), "minecraft:dirt"));
        }
    }

    // ---------------- 三种模式 ----------------

    public static Map<Long, String> placeLinear(List<Cell> tl, boolean lamp) {
        Map<Long, String> blocks = new HashMap<>();
        for (int i = 0; i < tl.size(); i++) {
            emit(blocks, i, 0, 0, tl.get(i), FACING_EAST_OUT, lamp);
        }
        return blocks;
    }

    public static Map<Long, String> placeU(List<Cell> tl, int rowLen, int rowGap, boolean lamp) {
        Map<Long, String> blocks = new HashMap<>();
        int perRow = Math.max(6, rowLen - 4);
        int rowCount = (tl.size() + perRow - 1) / perRow;

        for (int r = 0; r < rowCount; r++) {
            int from = r * perRow;
            int to = Math.min(tl.size(), from + perRow);
            List<Cell> row = tl.subList(from, to);
            int z = r * rowGap;
            boolean east = (r % 2 == 0);
            String facing = east ? FACING_EAST_OUT : FACING_WEST_OUT;
            int n = row.size();

            int xHead = east ? 0 : perRow + 2;
            blocks.put(pos(xHead, 0, z), repeater(1, facing));
            blocks.put(pos(xHead, -1, z), SUPPORT);

            for (int i = 0; i < n; i++) {
                int x = east ? (1 + i) : (perRow + 1 - i);
                emit(blocks, x, 0, z, row.get(i), facing, lamp);
            }

            if (r + 1 >= rowCount) continue;

            int xTail = east ? (n + 1) : (perRow + 1 - n);
            blocks.put(pos(xTail, 0, z), repeater(1, facing));
            blocks.put(pos(xTail, -1, z), SUPPORT);

            int outX = xTail + (east ? 1 : -1);
            int turnX = outX + (east ? 1 : -1);
            int zNext = (r + 1) * rowGap;
            int step = zNext > z ? 1 : -1;
            String faceZ = step > 0 ? FACING_SOUTH_OUT : FACING_NORTH_OUT;

            blocks.put(pos(outX, 0, z), CONDUCTOR_WIRE);
            blocks.put(pos(outX, -1, z), SUPPORT);

            int lo = Math.min(z, zNext), hi = Math.max(z, zNext);
            int k = 0;
            for (int zz = lo; zz <= hi; zz++, k++) {
                if (k > 0 && k % 12 == 0) {
                    blocks.put(pos(turnX, 0, zz), repeater(1, faceZ));
                } else {
                    blocks.put(pos(turnX, 0, zz), CONDUCTOR_WIRE);
                }
                blocks.put(pos(turnX, -1, zz), SUPPORT);
            }
        }
        return blocks;
    }

    public static Map<Long, String> place3D(List<Cell> tl, int rowLen, int rowGap,
                                            int rowsPerLayer, boolean lamp) {
        Map<Long, String> blocks = new HashMap<>();
        int rowCount = (tl.size() + rowLen - 1) / rowLen;
        int layerCount = (rowCount + rowsPerLayer - 1) / rowsPerLayer;
        int layerHeight = 3;

        int span = (rowsPerLayer - 1) * rowGap;
        int blockZ = span + layerHeight;

        for (int layer = 0; layer < layerCount; layer++) {
            int y = layer * layerHeight;
            boolean even = (layer % 2 == 0);
            int baseZ = even ? 0 : blockZ;

            List<Integer> order = new ArrayList<>();
            for (int i = 0; i < rowsPerLayer; i++) {
                order.add(even ? i : rowsPerLayer - 1 - i);
            }

            int layerFrom = layer * rowsPerLayer;
            int layerTo = Math.min(rowCount, layerFrom + rowsPerLayer);
            int k = 0;
            for (int r = layerFrom; r < layerTo; r++, k++) {
                int z = baseZ + order.get(k) * rowGap;
                boolean east = ((r) % 2 == 0);
                String facing = east ? FACING_EAST_OUT : FACING_WEST_OUT;
                int from = r * rowLen;
                int to = Math.min(tl.size(), from + rowLen);
                List<Cell> row = tl.subList(from, to);

                for (int i = 0; i < row.size(); i++) {
                    int x = east ? i : (rowLen - 1 - i);
                    emit(blocks, x, y, z, row.get(i), facing, lamp);
                }

                int lastX = east ? (row.size() - 1) : (rowLen - row.size());
                int outX = lastX + (east ? 1 : -1);

                if (k + 1 < layerTo - layerFrom) {
                    int zNext = baseZ + order.get(k + 1) * rowGap;
                    blocks.put(pos(outX, y, z), CONDUCTOR_WIRE);
                    blocks.put(pos(outX, y - 1, z), SUPPORT);
                    int step = zNext > z ? 1 : -1;
                    for (int zz = z + step; zz != zNext + step; zz += step) {
                        blocks.put(pos(outX, y, zz), CONDUCTOR_WIRE);
                        blocks.put(pos(outX, y - 1, zz), SUPPORT);
                    }
                } else if (layer + 1 < layerCount) {
                    blocks.put(pos(outX, y, z), CONDUCTOR_WIRE);
                    blocks.put(pos(outX, y - 1, z), SUPPORT);
                    int step = even ? 1 : -1;
                    int zz = z, yy = y;
                    for (int s = 0; s < layerHeight; s++) {
                        blocks.put(pos(outX, yy, zz + step), SUPPORT);
                        blocks.put(pos(outX, yy + 1, zz + step), CONDUCTOR_WIRE);
                        zz += step;
                        yy += 1;
                    }
                    blocks.put(pos(outX, yy, zz), CONDUCTOR_WIRE);
                    blocks.put(pos(outX, yy - 1, zz), SUPPORT);
                }
            }
        }
        return blocks;
    }

    public static Map<Long, String> place(List<Cell> tl, Mode mode,
                                          int rowLen, int rowGap, boolean lamp) {
        return switch (mode) {
            case LINEAR -> placeLinear(tl, lamp);
            case U -> placeU(tl, rowLen, rowGap, lamp);
            case THREE_D -> place3D(tl, rowLen, rowGap, 4, lamp);
        };
    }

    // ---------------- 拉杆与规范化 ----------------

    public static void addStarter(Map<Long, String> blocks) {
        blocks.put(pos(-1, 0, 0), "minecraft:lever[face=floor,facing=east,powered=false]");
        blocks.put(pos(-1, -1, 0), SUPPORT);
    }

    public record Normalized(Map<Long, String> blocks, int[] size, int noteLayer) {
    }

    public static Normalized normalize(Map<Long, String> blocks) {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (long k : blocks.keySet()) {
            int x = px(k), y = py(k), z = pz(k);
            minX = Math.min(minX, x); maxX = Math.max(maxX, x);
            minY = Math.min(minY, y); maxY = Math.max(maxY, y);
            minZ = Math.min(minZ, z); maxZ = Math.max(maxZ, z);
        }
        int dx = -minX, dy = -minY, dz = -minZ;
        Map<Long, String> out = new LinkedHashMap<>();
        // 按 Y -> Z -> X 排序，保证下层先摆
        List<Long> keys = new ArrayList<>(blocks.keySet());
        keys.sort((a, b) -> {
            int c = Integer.compare(py(a), py(b));
            if (c != 0) return c;
            c = Integer.compare(pz(a), pz(b));
            if (c != 0) return c;
            return Integer.compare(px(a), px(b));
        });
        for (long k : keys) {
            out.put(pos(px(k) + dx, py(k) + dy, pz(k) + dz), blocks.get(k));
        }
        int[] size = {maxX - minX + 1, maxY - minY + 1, maxZ - minZ + 1};
        return new Normalized(out, size, 0 + dy);
    }

    private Layout() {
    }
}

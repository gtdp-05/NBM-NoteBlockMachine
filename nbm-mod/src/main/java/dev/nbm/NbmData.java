package dev.nbm;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.command.argument.BlockArgumentParser;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.RegistryWrapper;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * .nbm 文件（gzip + JSON）的读取与解析。
 *
 * <pre>
 * {
 *   "format": "nbm/1",
 *   "mc": "1.21.1",
 *   "name": "twinkle",
 *   "size": [47, 4, 7],
 *   "palette": ["minecraft:repeater[delay=1,facing=east,locked=false]", ...],
 *   "data": [x, y, z, paletteIdx, ...]
 * }
 * </pre>
 */
public final class NbmData {

    public String name = "unnamed";
    public int sx, sy, sz;
    /** 元件层（中继器/音符盒那一层）在文件坐标里的 y，放置时对齐玩家脚下 */
    public int noteY = 0;
    public String[] palette;
    public int[] data;
    public int bpm, notes, tickLen;

    public static NbmData load(File file) throws IOException {
        try (var in = new GZIPInputStream(Files.newInputStream(file.toPath()));
             var reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {

            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            String fmt = root.has("format") ? root.get("format").getAsString() : "nbm/1";
            if (!fmt.startsWith("nbm/")) {
                throw new IOException("不认识的文件格式: " + fmt);
            }

            NbmData d = new NbmData();
            if (root.has("name")) d.name = root.get("name").getAsString();

            JsonArray size = root.getAsJsonArray("size");
            d.sx = size.get(0).getAsInt();
            d.sy = size.get(1).getAsInt();
            d.sz = size.get(2).getAsInt();

            if (root.has("origin")) {
                d.noteY = root.getAsJsonArray("origin").get(1).getAsInt();
            }

            JsonArray pal = root.getAsJsonArray("palette");
            d.palette = new String[pal.size()];
            for (int i = 0; i < pal.size(); i++) d.palette[i] = pal.get(i).getAsString();

            JsonArray arr = root.getAsJsonArray("data");
            d.data = new int[arr.size()];
            for (int i = 0; i < arr.size(); i++) d.data[i] = arr.get(i).getAsInt();

            if (d.data.length % 4 != 0) {
                throw new IOException("data 长度不是 4 的倍数: " + d.data.length);
            }
            if (root.has("bpm")) d.bpm = root.get("bpm").getAsInt();
            if (root.has("notes")) d.notes = root.get("notes").getAsInt();
            if (root.has("tickLen")) d.tickLen = root.get("tickLen").getAsInt();
            return d;
        }
    }

    public int blockCount() {
        return data.length / 4;
    }

    /** 旋转后的包围盒尺寸 */
    public int rotX(int rotation) {
        return (rotation & 1) == 0 ? sx : sz;
    }

    public int rotZ(int rotation) {
        return (rotation & 1) == 0 ? sz : sx;
    }

    /**
     * 把 (x,y,z) 从源坐标系旋到目标坐标系。
     * rotation: 0=不动 1=顺时针90 2=180 3=逆时针90（俯视顺时针计数）
     */
    public int[] rotate(int x, int z, int rotation) {
        return switch (rotation & 3) {
            case 1 -> new int[]{sz - 1 - z, x};
            case 2 -> new int[]{sx - 1 - x, sz - 1 - z};
            case 3 -> new int[]{z, sx - 1 - x};
            default -> new int[]{x, z};
        };
    }

    /**
     * 解析成可直接落地的条目列表。
     * 顺序保持文件里的 Y -> Z -> X（下层先放），避免红石在铺设过程中乱响。
     */
    public List<Entry> entries(RegistryWrapper.WrapperLookup registries, int rotation) {
        BlockState[] cache = new BlockState[palette.length];
        List<Entry> out = new ArrayList<>(blockCount());

        // BlockArgumentParser.block 需要 RegistryWrapper<Block>，不是 WrapperLookup
        RegistryWrapper<Block> blockReg = registries.getWrapperOrThrow(RegistryKeys.BLOCK);

        for (int i = 0; i < data.length; i += 4) {
            int x = data[i], y = data[i + 1], z = data[i + 2], idx = data[i + 3];
            if (idx < 0 || idx >= palette.length) continue;

            if (cache[idx] == null) {
                try {
                    var result = BlockArgumentParser.block(blockReg, palette[idx], false);
                    cache[idx] = result.blockState();
                } catch (Exception e) {
                    NoteBlockMusic.LOGGER.warn("无法解析 blockstate: {}", palette[idx], e);
                    continue;
                }
            }
            BlockState state = cache[idx];
            if (rotation != 0) {
                state = state.rotate(switch (rotation & 3) {
                    case 1 -> net.minecraft.util.BlockRotation.CLOCKWISE_90;
                    case 2 -> net.minecraft.util.BlockRotation.CLOCKWISE_180;
                    case 3 -> net.minecraft.util.BlockRotation.COUNTERCLOCKWISE_90;
                    default -> net.minecraft.util.BlockRotation.NONE;
                });
            }
            int[] rc = rotate(x, z, rotation);
            // 让 origin.y 对齐「元件层」，而不是文件坐标的 y=0
            out.add(new Entry(rc[0], y - noteY, rc[1], state));
        }
        return out;
    }

    public record Entry(int x, int y, int z, BlockState state) {
    }
}

package dev.nbm;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

/**
 * 独立自测入口：不依赖 Minecraft，直接跑 NBS -> .nbm
 *
 * 用法： java dev.nbm.SelfTest <song.nbs> [outDir]
 */
public final class SelfTest {

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.out.println("用法: SelfTest <song.nbs> [outDir]");
            return;
        }
        File nbs = new File(args[0]);
        File outDir = new File(args.length > 1 ? args[1] : ".");

        System.out.println("=== 1. 解析 NBS ===");
        NbsParser.Song song = NbsParser.parse(nbs);
        System.out.printf("  曲名 %s  作者 %s%n", song.name, song.author);
        System.out.printf("  version %d  tempo %d tick/s  长度 %d tick  层数 %d  音符 %d%n",
                song.version, song.ticksPerSecond, song.songLength,
                song.layerCount, song.notes.size());

        Map<Integer, int[]> st = new TreeMap<>();
        for (NbsParser.Note n : song.notes) {
            int[] a = st.computeIfAbsent(n.layer(), k -> new int[]{0, 999, -1});
            a[0]++;
            a[1] = Math.min(a[1], n.key());
            a[2] = Math.max(a[2], n.key());
        }
        for (Map.Entry<Integer, int[]> e : st.entrySet()) {
            int[] a = e.getValue();
            System.out.printf("    L%d  %d 音  key %d~%d%n", e.getKey(), a[0], a[1], a[2]);
        }

        System.out.println("=== 2. 转换（三种形状各跑一次）===");
        for (Layout.Mode mode : new Layout.Mode[]{
                Layout.Mode.U, Layout.Mode.LINEAR, Layout.Mode.THREE_D}) {
            NbsConverter.Options opt = new NbsConverter.Options();
            opt.mode = mode;
            opt.rowLen = mode == Layout.Mode.U ? 56 : 84;
            opt.drums = false;
            opt.maxVoices = 2;
            opt.lamp = true;
            opt.name = "selftest_" + mode.name().toLowerCase();

            try {
                NbsConverter.Result r = NbsConverter.convert(nbs, outDir, opt);
                System.out.printf("  %-8s %s  %d×%d×%d  %d 音符  %d 方块  %s%n",
                        mode, r.file.getName(), r.size[0], r.size[1], r.size[2],
                        r.notes, r.blocks, r.detail);
            } catch (Exception e) {
                System.out.printf("  %-8s 失败: %s%n", mode, e.getMessage());
            }
        }

        System.out.println("=== 3. 回读校验 ===");
        File[] produced = outDir.listFiles(
                (d, n) -> n.startsWith("selftest_") && n.endsWith(".nbm"));
        if (produced != null) {
            for (File f : produced) {
                try {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    try (GZIPInputStream gz = new GZIPInputStream(new FileInputStream(f))) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = gz.read(buf)) > 0) bos.write(buf, 0, n);
                    }
                    String json = bos.toString(StandardCharsets.UTF_8);
                    boolean ok = json.startsWith("{\"format\":\"nbm/1\"")
                            && json.contains("\"size\":[")
                            && json.contains("\"origin\":[0,")
                            && json.contains("\"palette\":[")
                            && json.contains("\"data\":[")
                            && json.endsWith("}");

                    String sizeStr = "?";
                    int i = json.indexOf("\"size\":[");
                    if (i > 0) {
                        int j = json.indexOf(']', i);
                        sizeStr = json.substring(i + 8, j);
                    }
                    // 数一下 data 里的元素个数
                    int di = json.indexOf("\"data\":[");
                    int dj = json.indexOf(']', di);
                    int commas = 0;
                    for (int k = di; k < dj; k++) if (json.charAt(k) == ',') commas++;

                    System.out.printf("  %-28s %s  %d 字节  size=[%s]  data元素=%d%n",
                            f.getName(), ok ? "OK" : "BAD", json.length(), sizeStr, commas + 1);
                } catch (Exception e) {
                    System.out.printf("  %-28s 失败: %s%n", f.getName(), e.getMessage());
                }
            }
        }
        System.out.println("完成");
    }

    private SelfTest() {
    }
}

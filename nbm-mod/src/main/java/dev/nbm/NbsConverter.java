package dev.nbm;


import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPOutputStream;

/**
 * NBS -> .nbm 转换器（纯 Java，不依赖外部程序）
 *
 * 流程：
 *   NbsParser 读谱 -> 按 0.1 秒网格归并 -> 音色分区分配 -> Layout 铺电路 -> 写 .nbm
 *
 * 音色分区是关键：单音色只有 25 个半音（note 0~24），
 * 而一首钢琴曲常常跨 30 个半音。硬折叠会毁掉旋律轮廓，
 * 所以按音高挑「装得下且音色最亮」的那个音色接力。
 */
public final class NbsConverter {

    /** 音色分区：装得下的第一个就用（按亮度排序） */
    private static final String[][] ZONES = {
            {"pling", "54", "78"},
            {"bell", "78", "102"},
            {"flute", "66", "90"},
            {"bass", "30", "54"},
            {"guitar", "42", "66"},
    };

    private static final double GRID = 0.1;      // 红石 tick = 0.1 秒

    public static final class Options {
        public Layout.Mode mode = Layout.Mode.U;
        public int rowLen = 56;
        public int rowGap = 4;
        public boolean lamp = true;      // 用红石灯当导体（信号可视化）
        public boolean drums = false;
        public int maxVoices = 2;
        public double startSec = -1;     // <0 表示自动
        public double windowSec = 62;    // 自动取多长的最密段落
        public String name = null;
    }

    public static final class Result {
        public File file;
        public int[] size;
        public int notes;
        public int ticks;
        public int blocks;
        public String detail;
    }

    // ---------------- 主流程 ----------------

    public static Result convert(File nbsFile, File outDir, Options opt) throws Exception {
        NbsParser.Song song = NbsParser.parse(nbsFile);

        // 1. NBS tick -> 红石 tick
        //    NBS 每 tick 秒数 = 1 / ticksPerSecond，缩放 = 该值 / 0.1
        double secPerTick = song.secondsPerTick();
        double scale = secPerTick / GRID;

        // 2. 按红石 tick 归并
        TreeMap<Integer, List<NbsParser.Note>> buckets = new TreeMap<>();
        for (NbsParser.Note n : song.notes) {
            int t = (int) Math.round(n.tick() * scale);
            buckets.computeIfAbsent(t, k -> new ArrayList<>()).add(n);
        }
        if (buckets.isEmpty()) throw new IllegalStateException("谱子里没有音符");

        // 3. 选窗口
        double startSec = opt.startSec;
        double win = opt.windowSec;
        if (startSec < 0) {
            startSec = densestStart(buckets, win);
        }
        int t0 = (int) Math.round(startSec / GRID);
        int t1 = t0 + (int) Math.round(win / GRID);
        if (t1 <= t0) throw new IllegalStateException("窗口长度非法");

        // 4. 每个时间点挑音
        List<Layout.Cell> tl = new ArrayList<>();
        tl.add(new Layout.Rep(1));
        int prev = -1;
        int placed = 0;
        int dropped = 0;

        for (Map.Entry<Integer, List<NbsParser.Note>> e : buckets.entrySet()) {
            int t = e.getKey() - t0;
            if (t < 0 || e.getKey() >= t1) continue;

            List<NbsParser.Note> group = e.getValue();
            List<int[]> tonal = new ArrayList<>();   // {midi, velocity}
            List<String> perc = new ArrayList<>();
            for (NbsParser.Note n : group) {
                String inst = NbsParser.instrumentName(n.instrument());
                int midi = NbsParser.keyToMidi(n.key());
                if (inst.equals("basedrum") || inst.equals("snare") || inst.equals("hat")) {
                    perc.add(inst);
                } else {
                    tonal.add(new int[]{midi, n.velocity()});
                }
            }
            tonal.sort((a, b) -> Integer.compare(b[0], a[0]));

            List<Layout.NoteCell> picked = new ArrayList<>();
            // slot 0 = 最高音（旋律），slot 1 = 最低音（低音）
            if (!tonal.isEmpty()) {
                picked.add(zoneCell(tonal.get(0)[0], 0));
            }
            if (tonal.size() > 1) {
                picked.add(zoneCell(tonal.get(tonal.size() - 1)[0], 1));
            }
            dropped += Math.max(0, tonal.size() - 2);

            // slot 2 = 底鼓（导体上方，只能 basedrum）
            if (opt.drums && perc.contains("basedrum") && opt.maxVoices >= 3) {
                picked.add(new Layout.NoteCell(60, "basedrum", 2));
            } else if (opt.drums && !perc.isEmpty() && opt.maxVoices >= 3 && picked.size() >= 2) {
                picked.set(1, new Layout.NoteCell(60, perc.get(0), 1));
            }

            picked.removeIf(c -> c == null);
            if (picked.isEmpty()) continue;

            if (prev >= 0) {
                int gap = t - prev;
                while (gap > 0) {
                    int d = Math.min(gap, 4);
                    tl.add(new Layout.Rep(d));
                    gap -= d;
                }
            }
            if (picked.size() == 1) {
                tl.add(picked.get(0));
            } else {
                tl.add(new Layout.Chord(picked));
            }
            placed++;
            prev = t;
        }

        if (placed == 0) throw new IllegalStateException("窗口内没有可放置的音符");

        // 5. 铺电路
        Map<Long, String> blocks = Layout.place(tl, opt.mode, opt.rowLen, opt.rowGap, opt.lamp);
        Layout.addStarter(blocks);
        Layout.Normalized norm = Layout.normalize(blocks);

        // 6. 写 .nbm
        String stem = opt.name != null ? opt.name
                : clean(stripExt(nbsFile.getName())) + "_" + opt.mode.name().toLowerCase();
        if (!outDir.isDirectory()) outDir.mkdirs();
        File out = new File(outDir, stem + ".nbm");
        writeNbm(out, norm, stem, placed, tl.size());

        Result r = new Result();
        r.file = out;
        r.size = norm.size();
        r.notes = placed;
        r.ticks = tl.size();
        r.blocks = norm.blocks().size();
        r.detail = String.format("窗口 %.0fs~%.0fs  丢弃复音 %d", startSec, startSec + win, dropped);
        return r;
    }

    // ---------------- 音色分区 ----------------

    /** 给一个 MIDI 挑音色；装不下就折八度 */
    private static Layout.NoteCell zoneCell(int midi, int slot) {
        for (String[] z : ZONES) {
            int lo = Integer.parseInt(z[1]), hi = Integer.parseInt(z[2]);
            if (midi >= lo && midi <= hi) return new Layout.NoteCell(midi, z[0], slot);
        }
        int bestDist = Integer.MAX_VALUE;
        String bestInst = "pling";
        int bestMidi = midi;
        for (String[] z : ZONES) {
            int lo = Integer.parseInt(z[1]), hi = Integer.parseInt(z[2]);
            int m = midi;
            while (m < lo) m += 12;
            while (m > hi) m -= 12;
            if (m < lo || m > hi) continue;
            int d = Math.abs(m - midi);
            if (d < bestDist) {
                bestDist = d;
                bestInst = z[0];
                bestMidi = m;
            }
        }
        return new Layout.NoteCell(bestMidi, bestInst, slot);
    }

    /** 找音符最密的窗口起点 */
    private static double densestStart(TreeMap<Integer, List<NbsParser.Note>> buckets, double winSec) {
        int winTicks = (int) Math.round(winSec / GRID);
        List<Integer> ticks = new ArrayList<>(buckets.keySet());
        int bestT = ticks.get(0);
        int bestN = -1;
        for (int i = 0; i < ticks.size(); i++) {
            int t0 = ticks.get(i);
            int n = 0;
            for (int j = i; j < ticks.size(); j++) {
                if (ticks.get(j) >= t0 + winTicks) break;
                n += buckets.get(ticks.get(j)).size();
            }
            if (n > bestN) {
                bestN = n;
                bestT = t0;
            }
        }
        return bestT * GRID;
    }

    // ---------------- .nbm 写入 ----------------

    /** 手写 JSON，零依赖（.nbm 里不会出现需要转义的字符） */
    private static void writeNbm(File out, Layout.Normalized norm,
                                 String name, int notes, int ticks) throws Exception {
        StringBuilder sb = new StringBuilder(1 << 20);
        sb.append("{\"format\":\"nbm/1\",\"mc\":\"1.21.1\",");
        sb.append("\"name\":\"").append(esc(name)).append("\",");
        sb.append("\"size\":[").append(norm.size()[0]).append(',')
                .append(norm.size()[1]).append(',').append(norm.size()[2]).append("],");
        sb.append("\"origin\":[0,").append(norm.noteLayer()).append(",0],");

        // palette
        Map<String, Integer> index = new LinkedHashMap<>();
        for (String v : norm.blocks().values()) {
            index.computeIfAbsent(v, k -> index.size());
        }
        sb.append("\"palette\":[");
        boolean first = true;
        for (String k : index.keySet()) {
            if (!first) sb.append(',');
            sb.append('"').append(esc(k)).append('"');
            first = false;
        }
        sb.append("],");

        // data: x,y,z,idx（norm.blocks() 已按 Y->Z->X 排好）
        sb.append("\"data\":[");
        first = true;
        for (Map.Entry<Long, String> e : norm.blocks().entrySet()) {
            if (!first) sb.append(',');
            sb.append(Layout.px(e.getKey())).append(',')
                    .append(Layout.py(e.getKey())).append(',')
                    .append(Layout.pz(e.getKey())).append(',')
                    .append(index.get(e.getValue()));
            first = false;
        }
        sb.append("],");
        sb.append("\"notes\":").append(notes).append(',');
        sb.append("\"tickLen\":").append(ticks);
        sb.append('}');

        byte[] raw = sb.toString().getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream fos = new FileOutputStream(out);
             GZIPOutputStream gz = new GZIPOutputStream(fos)) {
            gz.write(raw);
        }
    }

    private static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** 文件名里不能有空格和路径分隔符（后续要拼命令和路径） */
    private static String clean(String s) {
        return s.replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
    }

    private static String stripExt(String n) {
        int i = n.lastIndexOf('.');
        return i > 0 ? n.substring(0, i) : n;
    }

    private NbsConverter() {
    }
}

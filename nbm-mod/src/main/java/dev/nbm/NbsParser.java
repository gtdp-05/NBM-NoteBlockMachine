package dev.nbm;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * NBS（Note Block Studio）解析器 —— 纯 Java，零依赖
 *
 * 格式很简单：一小段 header + 一串定长 note 记录。
 * 官方规范（OpenNBS/NoteBlockStudio wiki）：
 *
 *   Header
 *     short  song_length   v0 才有；v1+ 时这里恒为 0，用来判断版本
 *     byte   version       v1+
 *     byte   default_instruments
 *     short  song_length
 *     short  song_layers
 *     string song_name / author / original_author / description
 *     short  tempo         单位：tick/秒 × 100
 *     byte   auto_saving / auto_saving_duration / time_signature
 *     int    minutes_spent / left_clicks / right_clicks
 *            blocks_added / blocks_removed
 *     string song_origin
 *     byte   loop / max_loop_count     v4+
 *     short  loop_start                v6+
 *
 *   Note（每条 6~8 字节，跳过的 tick 用 jump_ticks 表示）
 *     short  jump_ticks   0 表示这是一个真音符
 *     byte   instrument / key / velocity / panning / pitch
 *
 * 关键换算：
 *   key 是绝对音高，key 36 = F#3 = MIDI 54 = 音符盒 note 0
 *   tempo 是 tick/秒 × 100，所以每 tick 秒数 = 100 / tempo
 */
public final class NbsParser {

    /** 一条音符 */
    public record Note(int tick, int layer, int instrument, int key, int velocity) {
    }

    /** 解析结果 */
    public static final class Song {
        public String name = "";
        public String author = "";
        public String description = "";
        public int version;
        public int ticksPerSecond = 10;   // 已从 tempo/100 换算
        public int songLength;
        public int layerCount;
        public final List<Note> notes = new ArrayList<>();

        public double secondsPerTick() {
            return 1.0 / Math.max(1, ticksPerSecond);
        }
    }

    public static Song parse(File file) throws IOException {
        try (DataInputStream in = new DataInputStream(new FileInputStream(file))) {
            Song s = new Song();

            // ---- header ----
            int first = readShortLE(in);
            if (first == 0) {
                s.version = in.readByte() & 0xFF;
                int defaultInstruments = in.readByte() & 0xFF;   // 用不到
                s.songLength = readShortLE(in);
            } else {
                s.version = 0;
                s.songLength = first;
            }

            s.layerCount = readShortLE(in);
            s.name = readString(in);
            s.author = readString(in);
            String originalAuthor = readString(in);
            s.description = readString(in);

            int tempo = readShortLE(in);    // tick/秒 × 100
            s.ticksPerSecond = Math.max(1, tempo / 100);

            if (s.version >= 3) {
                in.readByte();   // auto_saving
                in.readByte();   // auto_saving_duration
                in.readByte();   // time_signature
                readIntLE(in);   // minutes_spent
                readIntLE(in);   // left_clicks
                readIntLE(in);   // right_clicks
                readIntLE(in);   // blocks_added
                readIntLE(in);   // blocks_removed
                readString(in);  // song_origin
            }
            if (s.version >= 4) {
                in.readByte();   // loop
                in.readByte();   // max_loop_count
            }
            if (s.version >= 4) {
                readShortLE(in);  // loop_start —— v4 就有，不是 v6
            }

            // ---- notes ----
            // NBS 是「嵌套跳跃流」，和 pynbs 的 jump() 生成器等价：
            //
            //   short tJump      非 0 -> tick += tJump，进入该 tick
            //       short lJump  非 0 -> layer += lJump，读一个音符
            //       short lJump  非 0 -> layer += lJump，读一个音符
            //       short 0      -> 本 tick 结束，回到外层
            //   short tJump      ...
            //   short 0          -> 全曲结束
            //
            // v4+ 的音符是 8 字节：
            //   byte instrument, byte key, byte velocity, byte panning, short pitch(小端)
            int tick = -1;
            try {
                while (true) {
                    if (in.available() < 2) break;
                    int tJump = readShortLE(in);
                    if (tJump == 0) break;
                    tick += tJump;

                    int layer = -1;
                    while (true) {
                        if (in.available() < 2) break;
                        int lJump = readShortLE(in);
                        if (lJump == 0) break;
                        layer += lJump;

                        int inst = in.readUnsignedByte();
                        int key = in.readUnsignedByte();
                        int velocity = 100;
                        if (s.version >= 4) {
                            velocity = in.readUnsignedByte();
                            in.readUnsignedByte();      // panning
                            readShortLE(in);            // pitch：2 字节
                        }
                        s.notes.add(new Note(tick, layer, inst, key, velocity));
                    }
                }
            } catch (java.io.EOFException eof) {
                // 谱子末尾不整齐时容忍截断
            }
            return s;
        }
    }


    // ---------------- 小端读取 ----------------
    // NBS 是小端序，DataInputStream.readShort/readInt 是大端，必须自己读

    private static int readShortLE(DataInputStream in) throws IOException {
        int b0 = in.readUnsignedByte();
        int b1 = in.readUnsignedByte();
        return (b1 << 8) | b0;
    }

    private static int readIntLE(DataInputStream in) throws IOException {
        int b0 = in.readUnsignedByte();
        int b1 = in.readUnsignedByte();
        int b2 = in.readUnsignedByte();
        int b3 = in.readUnsignedByte();
        return (b3 << 24) | (b2 << 16) | (b1 << 8) | b0;
    }

    private static String readString(DataInputStream in) throws IOException {
        int len = readIntLE(in);
        if (len <= 0 || len > 1 << 20) return "";
        byte[] buf = new byte[len];
        in.readFully(buf);
        return new String(buf, StandardCharsets.UTF_8);
    }

    /** NBS key -> MIDI（key 36 = F#3 = MIDI 54） */
    public static int keyToMidi(int key) {
        return key + 18;
    }

    /** NBS instrument id -> 音符盒音色名 */
    public static String instrumentName(int id) {
        return switch (id) {
            case 0 -> "harp";
            case 1 -> "bass";
            case 2 -> "basedrum";
            case 3 -> "snare";
            case 4 -> "hat";
            case 5 -> "guitar";
            case 6 -> "flute";
            case 7 -> "bell";
            case 8 -> "chime";
            case 9 -> "xylophone";
            case 10 -> "iron_xylophone";
            case 11 -> "cow_bell";
            case 12 -> "didgeridoo";
            case 13 -> "bit";
            case 14 -> "banjo";
            case 15 -> "pling";
            default -> "harp";
        };
    }

    private NbsParser() {
    }
}

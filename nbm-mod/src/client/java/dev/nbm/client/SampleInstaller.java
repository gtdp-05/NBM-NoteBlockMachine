package dev.nbm.client;

import net.fabricmc.loader.api.FabricLoader;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 首次启动时把内置示例曲目释放到 config/noteblockmusic/
 *
 * 规则：
 *   1. 目标文件已存在就跳过 —— 绝不覆盖玩家的东西
 *   2. 任何异常都吞掉 —— 装不上示例不该影响游戏启动
 *   3. 只放 jar 里确实带了的（用 manifest 列表，缺了自动跳过）
 */
public final class SampleInstaller {

    /** 打进 jar 的示例（/assets/nbm/samples/<name>.nbm） */
    private static final String[] SAMPLES = {
            "FlowerAuto_u",
            "drumtest_u",
    };

    public static void install() {
        Path dir = FabricLoader.getInstance().getConfigDir().resolve("noteblockmusic");
        try {
            Files.createDirectories(dir);
        } catch (Exception e) {
            return;
        }

        int copied = 0;
        for (String name : SAMPLES) {
            Path target = dir.resolve(name + ".nbm");
            if (Files.exists(target)) continue;

            String res = "/assets/nbm/samples/" + name + ".nbm";
            try (InputStream in = SampleInstaller.class.getResourceAsStream(res)) {
                if (in == null) continue;
                Path tmp = dir.resolve(name + ".nbm.tmp");
                Files.copy(in, tmp, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                Files.move(tmp, target,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                copied++;
            } catch (Exception ignored) {
            }
        }

        if (copied > 0) {
            dev.nbm.NoteBlockMusic.LOGGER.info(
                    "[nbm] 已释放 {} 个内置示例到 {}", copied, dir);
        }
    }

    private SampleInstaller() {
    }
}

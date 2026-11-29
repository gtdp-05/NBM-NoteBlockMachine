package dev.nbm;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * 服务端入口。
 *
 * 命令：
 *   /nbm list                          列出数据目录下的 .nbm 文件
 *   /nbm place <file> [rot] [x y z]    从指定起点（缺省=玩家脚下）分批放置
 *   /nbm preview <file> [rot]          报尺寸/起点/方块数
 *   /nbm undo                          撤销上一次放置
 *   /nbm unforce                       取消放置时自动加的区块强制加载
 */
public class NoteBlockMusic implements ModInitializer {

    public static final String MOD_ID = "nbm";
    public static final Logger LOGGER = LoggerFactory.getLogger("NoteBlockMusic");

    private static final SuggestionProvider<ServerCommandSource> FILES = (ctx, builder) -> {
        for (String s : listFiles()) {
            builder.suggest(s);
        }
        return builder.buildFuture();
    };

    public static Path dataDir() {
        Path p = FabricLoader.getInstance().getConfigDir().resolve("noteblockmusic");
        try {
            Files.createDirectories(p);
        } catch (Exception e) {
            LOGGER.warn("无法创建数据目录 {}", p, e);
        }
        return p;
    }

    public static List<String> listFiles() {
        List<String> out = new ArrayList<>();
        try (Stream<Path> s = Files.list(dataDir())) {
            s.filter(p -> p.getFileName().toString().endsWith(".nbm"))
                    .map(p -> p.getFileName().toString().replace(".nbm", ""))
                    .sorted()
                    .forEach(out::add);
        } catch (Exception e) {
            LOGGER.warn("扫描数据目录失败", e);
        }
        return out;
    }

    public static File resolve(String name) {
        return dataDir().resolve(name.endsWith(".nbm") ? name : name + ".nbm").toFile();
    }

    @Override
    public void onInitialize() {
        Placer.register();
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, env) ->
                dispatcher.register(CommandManager.literal("nbm")
                        .requires(src -> src.hasPermissionLevel(2))
                        .then(listCmd())
                        .then(placeCmd())
                        .then(previewCmd())
                        .then(undoCmd())
                        .then(unforceCmd())
                ));
    }

    // ---------------- 各子命令 ----------------

    private static LiteralArgumentBuilder<ServerCommandSource> listCmd() {
        return CommandManager.literal("list").executes(ctx -> {
            List<String> files = listFiles();
            ServerCommandSource src = ctx.getSource();
            if (files.isEmpty()) {
                src.sendFeedback(() -> Text.literal(
                        "数据目录是空的：" + dataDir().toAbsolutePath()), false);
            } else {
                src.sendFeedback(() -> Text.literal(
                        "可用文件 (" + files.size() + "): " + String.join(", ", files)), false);
            }
            return files.size();
        });
    }

    private static LiteralArgumentBuilder<ServerCommandSource> placeCmd() {
        return CommandManager.literal("place")
                .then(CommandManager.argument("file", StringArgumentType.string())
                        .suggests(FILES)
                        .executes(ctx -> doPlace(ctx.getSource(),
                                StringArgumentType.getString(ctx, "file"), 0, null))
                        .then(CommandManager.argument("rot", IntegerArgumentType.integer(0, 3))
                                .executes(ctx -> doPlace(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "file"),
                                        IntegerArgumentType.getInteger(ctx, "rot"), null))
                                .then(CommandManager.argument("x", IntegerArgumentType.integer())
                                        .then(CommandManager.argument("y", IntegerArgumentType.integer())
                                                .then(CommandManager.argument("z", IntegerArgumentType.integer())
                                                        .executes(ctx -> doPlace(ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "file"),
                                                                IntegerArgumentType.getInteger(ctx, "rot"),
                                                                new BlockPos(
                                                                        IntegerArgumentType.getInteger(ctx, "x"),
                                                                        IntegerArgumentType.getInteger(ctx, "y"),
                                                                        IntegerArgumentType.getInteger(ctx, "z"))
                                                        ))
                                                )
                                        )
                                )
                        )
                );
    }

    private static LiteralArgumentBuilder<ServerCommandSource> previewCmd() {
        return CommandManager.literal("preview")
                .then(CommandManager.argument("file", StringArgumentType.string())
                        .suggests(FILES)
                        .executes(ctx -> doPreview(ctx.getSource(),
                                StringArgumentType.getString(ctx, "file"), 0))
                        .then(CommandManager.argument("rot", IntegerArgumentType.integer(0, 3))
                                .executes(ctx -> doPreview(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "file"),
                                        IntegerArgumentType.getInteger(ctx, "rot")))
                        )
                );
    }

    private static LiteralArgumentBuilder<ServerCommandSource> undoCmd() {
        return CommandManager.literal("undo").executes(ctx -> {
            int n = Placer.undoLast(ctx.getSource().getWorld());
            if (n < 0) {
                ctx.getSource().sendError(Text.literal("没有可撤销的放置记录"));
                return 0;
            }
            ctx.getSource().sendFeedback(() -> Text.literal("已撤销 " + n + " 个方块"), false);
            return n;
        });
    }

    private static LiteralArgumentBuilder<ServerCommandSource> unforceCmd() {
        return CommandManager.literal("unforce").executes(ctx -> {
            int n = Placer.unforceAll(ctx.getSource().getWorld());
            ctx.getSource().sendFeedback(() -> Text.literal(
                    "已取消 " + n + " 个区块的强制加载"), false);
            return n;
        });
    }

    // ---------------- 执行体 ----------------

    private static BlockPos originOrDefault(ServerCommandSource src, BlockPos given) {
        return given != null ? given : BlockPos.ofFloored(src.getPosition());
    }

    private static int doPlace(ServerCommandSource src, String file, int rot, BlockPos given) {
        File f = resolve(file);
        if (!f.isFile()) {
            src.sendError(Text.literal("找不到文件: " + f.getAbsolutePath()));
            return 0;
        }
        try {
            NbmData data = NbmData.load(f);
            var entries = data.entries(src.getRegistryManager(), rot);
            BlockPos origin = originOrDefault(src, given);
            Placer.enqueue(src.getWorld(), origin, entries, data.name, src);
            src.sendFeedback(() -> Text.literal(String.format(
                    "开始放置 %s：%d 个方块，起点 (%d, %d, %d)，旋转 %d°",
                    data.name, entries.size(),
                    origin.getX(), origin.getY(), origin.getZ(), rot * 90)), true);
            return entries.size();
        } catch (Exception e) {
            LOGGER.error("放置失败", e);
            src.sendError(Text.literal("读取/放置失败: " + e.getMessage()));
            return 0;
        }
    }

    /**
     * 服务端 preview 只做信息查询。真正的线框由客户端 mod 的 /nbmp 在本地画。
     */
    private static int doPreview(ServerCommandSource src, String file, int rot) {
        File f = resolve(file);
        if (!f.isFile()) {
            src.sendError(Text.literal("找不到文件: " + f.getAbsolutePath()));
            return 0;
        }
        try {
            NbmData data = NbmData.load(f);
            BlockPos origin = originOrDefault(src, null);
            src.sendFeedback(() -> Text.literal(String.format(
                    "%s：%d×%d×%d，起点 (%d, %d, %d)，旋转 %d°，%d 个方块。"
                            + "装客户端 mod 时用 /nbmp %s %d 看线框；确认后 /nbm place %s %d",
                    data.name, data.rotX(rot), data.sy, data.rotZ(rot),
                    origin.getX(), origin.getY(), origin.getZ(), rot * 90, data.blockCount(),
                    file, rot, file, rot)), false);
            return 1;
        } catch (Exception e) {
            src.sendError(Text.literal("读取失败: " + e.getMessage()));
            return 0;
        }
    }
}

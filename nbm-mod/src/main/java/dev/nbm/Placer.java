package dev.nbm;

import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 分批放置器。
 *
 * 为什么要分批：一首 3 分钟曲子的机器可能有三万个方块，一次性 setBlockState
 * 会在一 tick 内造成几万次方块更新，服务端直接假死。每 tick 放 BATCH 个，
 * 大机器也就几秒钟铺完，玩家看得到进度。
 *
 * 为什么要按 Y 升序铺：红石信号是从总线（最下层）往上走的。先铺下层，
 * 上层红石粉放上去时就能自然接上；反过来先铺红石粉会让它们停留在
 * power=0 的未连接状态。
 */
public final class Placer {

    /** 每 tick 最多放多少个方块。8192 在普通服务端上基本感觉不到卡顿。 */
    private static final int BATCH = 8192;

    private static final Deque<Job> JOBS = new ArrayDeque<>();

    /** 撤销栈：每次 place 压一层，/nbm undo 弹一层 */
    private static final Deque<List<Snapshot>> UNDO = new ArrayDeque<>();

    public record Snapshot(BlockPos pos, net.minecraft.block.BlockState state) {
    }

    public static void register() {
        net.minecraft.server.MinecraftServer.class.getName(); // 仅用于确保类加载顺序
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (JOBS.isEmpty()) return;
            Job job = JOBS.peek();
            if (job == null) return;
            job.tick();
            if (job.done()) JOBS.poll();
        });
    }

    /** 记录本次会话强加载过的区块，供 /nbm unforce 取消 */
    private static final List<int[]> FORCED = new ArrayList<>();

    public static int unforceAll(ServerWorld world) {
        int n = 0;
        for (int[] c : FORCED) {
            world.setChunkForced(c[0], c[1], false);
            n++;
        }
        FORCED.clear();
        return n;
    }

    public static boolean busy() {
        return !JOBS.isEmpty();
    }

    public static void enqueue(ServerWorld world, BlockPos origin, List<NbmData.Entry> entries,
                               String label, net.minecraft.server.command.ServerCommandSource source) {
        if (entries.isEmpty()) {
            source.sendError(Text.literal("文件里没有可放置的方块"));
            return;
        }
        JOBS.add(new Job(world, origin, entries, label, source));
    }

    public static int undoLast(ServerWorld world) {
        List<Snapshot> snaps = UNDO.poll();
        if (snaps == null) return -1;
        // 逆序恢复，先拆上层再拆下层
        for (int i = snaps.size() - 1; i >= 0; i--) {
            Snapshot s = snaps.get(i);
            world.setBlockState(s.pos(), s.state(), Block.NOTIFY_LISTENERS);
        }
        return snaps.size();
    }

    private static final class Job {
        private final ServerWorld world;
        private final BlockPos origin;
        private final List<NbmData.Entry> entries;
        private final String label;
        private final net.minecraft.server.command.ServerCommandSource source;
        private final List<Snapshot> snapshots = new ArrayList<>();
        private int cursor = 0;
        private final int total;

        Job(ServerWorld world, BlockPos origin, List<NbmData.Entry> entries,
            String label, net.minecraft.server.command.ServerCommandSource source) {
            this.world = world;
            this.origin = origin;
            this.entries = entries;
            this.label = label;
            this.source = source;
            this.total = entries.size();
        }

        void tick() {
            int placed = 0;
            BlockPos.Mutable pos = new BlockPos.Mutable();
            while (cursor < total && placed < BATCH) {
                NbmData.Entry e = entries.get(cursor++);
                pos.set(origin.getX() + e.x(), origin.getY() + e.y(), origin.getZ() + e.z());

                // 记录原始方块，供 /nbm undo 精确还原（保留完整 blockstate）
                var existing = world.getBlockState(pos);
                snapshots.add(new Snapshot(pos.toImmutable(), existing));

                // NOTIFY_LISTENERS：客户端能看到变化，但不触发邻居更新 -> 不会中途乱响
                world.setBlockState(pos, e.state(), Block.NOTIFY_LISTENERS);
                placed++;
            }

            if (cursor / BATCH % 8 == 0) {
                source.sendFeedback(
                        () -> Text.literal(String.format("铺设中 %d/%d (%.0f%%)",
                                cursor, total, 100.0 * cursor / total)), false);
            }
        }

        boolean done() {
            if (cursor < total) return false;
            // 全部铺完之后统一触发一次红石更新，让 power / 连接状态重新计算。
            // 注意：updateNeighborsAlways(pos) 只通知 pos 的邻居，红石粉自己不会重算，
            // 所以这里反过来——从每一个邻居出发，把「你旁边变了」这个消息打给红石粉，
            // 红石粉的 neighborUpdate 才会跑起来重算连接形状和信号强度。
            BlockPos.Mutable pos = new BlockPos.Mutable();
            int updated = 0;
            for (NbmData.Entry e : entries) {
                if (!e.state().isOf(Blocks.REDSTONE_WIRE)) continue;
                pos.set(origin.getX() + e.x(), origin.getY() + e.y(), origin.getZ() + e.z());
                BlockPos p = pos.toImmutable();
                for (net.minecraft.util.math.Direction d : net.minecraft.util.math.Direction.values()) {
                    BlockPos np = p.offset(d);
                    world.updateNeighbor(p, world.getBlockState(np).getBlock(), np);
                }
                updated++;
            }
            // LINEAR 模式必须常驻加载：中继器链一旦有 chunk 卸载，信号会永久卡死在那里
            int chunks = forceLoad();
            UNDO.push(snapshots);
            final int u = updated;
            source.sendFeedback(() -> Text.literal(String.format(
                    "完成：%s，%d 个方块，刷新 %d 个红石粉，强制加载 %d 个区块。"
                            + "走到起点拉一下拉杆即可播放。", label, total, u, chunks)), false);
            return true;
        }

        /** 强加载机器覆盖的所有区块，返回区块数。原版上限 256。 */
        private int forceLoad() {
            int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
            int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
            for (NbmData.Entry e : entries) {
                minX = Math.min(minX, e.x());
                maxX = Math.max(maxX, e.x());
                minZ = Math.min(minZ, e.z());
                maxZ = Math.max(maxZ, e.z());
            }
            int cx0 = (origin.getX() + minX) >> 4, cx1 = (origin.getX() + maxX) >> 4;
            int cz0 = (origin.getZ() + minZ) >> 4, cz1 = (origin.getZ() + maxZ) >> 4;
            int n = 0;
            for (int cx = cx0; cx <= cx1; cx++) {
                for (int cz = cz0; cz <= cz1; cz++) {
                    world.setChunkForced(cx, cz, true);
                    FORCED.add(new int[]{cx, cz});
                    n++;
                }
            }
            return n;
        }
    }

    private Placer() {
    }
}

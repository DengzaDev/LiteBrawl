package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 清理世界里已有的生物。
 *
 * <p>光取消 EntitySpawnEvent 只能挡住「新生成」，从存档区块里读出来的旧怪不会触发那个事件，
 * 所以这里再加两道：启动时全量扫一遍、区块加载时扫该区块，外加一个定时兜底。</p>
 *
 * <p>假人（tag = litebrawl:bot）和 NPC 盔甲架会被跳过。</p>
 */
public final class MobCleanupService implements Listener {

    private static final String BOT_TAG = "litebrawl:bot";
    private static final int CHUNKS_PER_TICK = 6;

    private final LiteBrawlPlugin plugin;
    private PlatformScheduler.Handle task;
    private BukkitTask sweepTask;
    private boolean sweeping;

    public MobCleanupService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        if (!shouldClean()) {
            return;
        }
        if (PlatformScheduler.isFolia()) {
            plugin.getLogger().warning("Folia 模式下生物兜底扫描只使用 ChunkLoadEvent，"
                    + "不启动全服区块定时扫描。");
            return;
        }
        scheduleSweep();
        long ticks = plugin.settings().mobCleanupSeconds() * 20L;
        task = PlatformScheduler.runTimer(plugin, ticks, ticks, this::scheduleSweep);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        if (sweepTask != null) {
            sweepTask.cancel();
            sweepTask = null;
        }
        sweeping = false;
    }

    public void restart() {
        stop();
        start();
    }

    private boolean shouldClean() {
        return !plugin.settings().mobSpawn() && plugin.settings().removeExistingMobs();
    }

    private void scheduleSweep() {
        if (!shouldClean() || sweeping) {
            return;
        }
        List<Chunk> chunks = new ArrayList<>();
        for (World world : Bukkit.getWorlds()) {
            if (!plugin.maps().isManagedWorld(world)) {
                continue;
            }
            Collections.addAll(chunks, world.getLoadedChunks());
        }
        if (chunks.isEmpty()) {
            return;
        }
        sweeping = true;
        int[] index = {0};
        int[] removed = {0};
        sweepTask = new org.bukkit.scheduler.BukkitRunnable() {
            @Override
            public void run() {
                int processed = 0;
                while (processed++ < CHUNKS_PER_TICK && index[0] < chunks.size()) {
                    Chunk chunk = chunks.get(index[0]++);
                    if (!chunk.isLoaded()) {
                        continue;
                    }
                    for (Entity entity : chunk.getEntities()) {
                        if (shouldRemove(entity)) {
                            entity.remove();
                            removed[0]++;
                        }
                    }
                }
                if (index[0] >= chunks.size()) {
                    cancel();
                    sweepTask = null;
                    sweeping = false;
                    if (removed[0] > 0) {
                        plugin.getLogger().info("清理了 " + removed[0] + " 个世界生物");
                    }
                }
            }
        }.runTaskTimer(plugin, 1L, 1L);
    }

    @EventHandler
    public void onChunkLoad(ChunkLoadEvent event) {
        if (!shouldClean() || !plugin.maps().isManagedWorld(event.getWorld())) {
            return;
        }
        Chunk chunk = event.getChunk();
        for (Entity entity : chunk.getEntities()) {
            if (shouldRemove(entity)) {
                entity.remove();
            }
        }
    }

    /** 玩家、假人、盔甲架（NPC）以外的 LivingEntity 都要清掉。 */
    private boolean shouldRemove(Entity entity) {
        if (!(entity instanceof LivingEntity)) {
            return false;
        }
        if (entity instanceof Player || entity instanceof ArmorStand) {
            return false;
        }
        return !entity.getScoreboardTags().contains(BOT_TAG);
    }
}

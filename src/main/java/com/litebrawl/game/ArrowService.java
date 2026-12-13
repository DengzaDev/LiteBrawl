package com.litebrawl.game;

import org.bukkit.event.player.PlayerPickupArrowEvent;
import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 箭矢规则：不能捡、落地 3 秒后自动消失。
 *
 * <p>箭由箭袋机制自动补充，地面上的箭只是「残留物」，不该被拾取也不该长期堆积。
 * 两种形态都处理：插在地上的 Arrow 实体，以及掉在地上的箭头物品。</p>
 */
public final class ArrowService implements Listener {

    private final LiteBrawlPlugin plugin;
    /** 只追踪装备了箭矢轨迹的玩家箭：arrow uuid -> shooter uuid */
    private final Map<UUID, UUID> trailArrows = new ConcurrentHashMap<>();
    private BukkitTask trailTask;

    public ArrowService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        trailTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickTrails, 20L, 4L);
    }

    public void stop() {
        if (trailTask != null) {
            trailTask.cancel();
            trailTask = null;
        }
        trailArrows.clear();
    }

    public void restart() {
        stop();
        start();
    }

    private void tickTrails() {
        if (!plugin.features().projectileTrails()) {
            trailArrows.clear();
            return;
        }
        for (Map.Entry<UUID, UUID> entry : trailArrows.entrySet()) {
            org.bukkit.entity.Entity entity = Bukkit.getEntity(entry.getKey());
            Player player = Bukkit.getPlayer(entry.getValue());
            if (!(entity instanceof Arrow arrow) || !arrow.isValid()
                    || player == null || !player.isOnline() || !plugin.game().isPlaying(player)) {
                trailArrows.remove(entry.getKey());
                continue;
            }
            plugin.cosmetics().playProjectileTrail(player, arrow.getLocation());
        }
    }

    @EventHandler
    public void onLaunch(ProjectileLaunchEvent event) {
        if (!plugin.features().projectileTrails()
                || !(event.getEntity() instanceof Arrow arrow)
                || !(arrow.getShooter() instanceof Player player)
                || !plugin.game().isPlaying(player)
                || plugin.cosmetics().equipped(player,
                com.litebrawl.cosmetic.CosmeticType.PROJECTILE_TRAIL) == null) {
            return;
        }
        trailArrows.put(arrow.getUniqueId(), player.getUniqueId());
    }

    /** 插在地上的箭：禁止拾取，N 秒后移除。 */
    @EventHandler
    public void onPickupArrow(PlayerPickupArrowEvent event) {
        if (!plugin.game().isPlaying(event.getPlayer())) {
            return;
        }
        event.setCancelled(true);
    }

    @EventHandler
    public void onArrowHit(ProjectileHitEvent event) {
        if (!(event.getEntity() instanceof Arrow arrow)) {
            return;
        }
        if (!plugin.maps().isManagedWorld(arrow.getWorld())) {
            return;
        }
        trailArrows.remove(arrow.getUniqueId());
        scheduleRemoval(arrow);
    }

    /** 掉在地上的箭头物品：N 秒后移除。 */
    @EventHandler
    public void onItemSpawn(ItemSpawnEvent event) {
        Item item = event.getEntity();
        if (plugin.maps().isManagedWorld(item.getWorld())
                && item.getItemStack().getType() == Material.ARROW) {
            scheduleRemoval(item);
        }
    }

    /** 普通拾取也拦掉，避免通过 Shift 点击等方式绕过。 */
    @EventHandler
    public void onPickupItem(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player)) {
            return;
        }
        if (plugin.game().isPlaying((Player) event.getEntity())
                && event.getItem().getItemStack().getType() == Material.ARROW) {
            event.setCancelled(true);
        }
    }

    private void scheduleRemoval(org.bukkit.entity.Entity entity) {
        long ticks = Math.max(1, plugin.settings().arrowGroundSeconds()) * 20L;
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            trailArrows.remove(entity.getUniqueId());
            if (entity.isValid()) {
                entity.remove();
            }
        }, ticks);
    }
}

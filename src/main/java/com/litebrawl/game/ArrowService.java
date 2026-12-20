package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.cosmetic.Cosmetic;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.EnderPearl;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerPickupArrowEvent;

import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 玩家投掷物规则：
 * 箭和末影珍珠统一追踪发射者；玩家死亡、回大厅或断线时清除其残留投射物；
 * 未命中/未落地的投射物最多存活 15 秒，落地箭仍按 arrow-ground-seconds 清理。
 */
public final class ArrowService implements Listener {

    private static final long PROJECTILE_AIR_MILLIS = 15_000L;

    private record Trail(Arrow arrow, UUID shooterId, Cosmetic cosmetic) {
    }

    private record TrackedProjectile(Projectile projectile, UUID shooterId, long launchedAt) {
    }

    private final LiteBrawlPlugin plugin;
    private final Map<UUID, Trail> trailArrows = new ConcurrentHashMap<>();
    private final Map<UUID, TrackedProjectile> projectiles = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> projectilesByShooter = new ConcurrentHashMap<>();
    private PlatformScheduler.Handle trailTask;
    private PlatformScheduler.Handle projectileTask;

    public ArrowService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        trailTask = PlatformScheduler.runTimer(plugin, 20L, 4L, this::tickTrails);
        projectileTask = PlatformScheduler.runTimer(plugin, 20L, 20L, this::tickProjectiles);
    }

    public void stop() {
        if (trailTask != null) {
            trailTask.cancel();
            trailTask = null;
        }
        if (projectileTask != null) {
            projectileTask.cancel();
            projectileTask = null;
        }
        trailArrows.clear();
        projectiles.clear();
        projectilesByShooter.clear();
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
        for (Map.Entry<UUID, Trail> entry : trailArrows.entrySet()) {
            Trail trail = entry.getValue();
            if (PlatformScheduler.isFolia()) {
                PlatformScheduler.runEntity(plugin, trail.arrow(),
                        () -> tickTrail(entry.getKey(), trail));
            } else {
                tickTrail(entry.getKey(), trail);
            }
        }
    }

    private void tickTrail(UUID arrowId, Trail trail) {
        Arrow arrow = trail.arrow();
        Player player = Bukkit.getPlayer(trail.shooterId());
        if (!arrow.isValid()
                || player == null || !player.isOnline() || !plugin.game().isPlaying(player)) {
            trailArrows.remove(arrowId, trail);
            return;
        }
        plugin.cosmetics().playProjectileTrail(trail.cosmetic(), arrow.getLocation());
    }

    private void tickProjectiles() {
        long now = System.currentTimeMillis();
        for (UUID id : new ArrayList<>(projectiles.keySet())) {
            TrackedProjectile tracked = projectiles.get(id);
            if (tracked == null) {
                continue;
            }
            if (PlatformScheduler.isFolia()) {
                PlatformScheduler.runEntity(plugin, tracked.projectile(),
                        () -> checkExpired(id, now));
            } else {
                checkExpired(id, now);
            }
        }
    }

    private void checkExpired(UUID projectileId, long now) {
        TrackedProjectile tracked = projectiles.get(projectileId);
        if (tracked == null) {
            return;
        }
        if (!tracked.projectile().isValid()) {
            untrack(projectileId);
        } else if (projectileExpired(tracked.launchedAt(), now)) {
            untrack(projectileId);
            removeEntity(tracked.projectile());
        }
    }

    static boolean projectileExpired(long launchedAt, long now) {
        return now - launchedAt >= PROJECTILE_AIR_MILLIS;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLaunch(ProjectileLaunchEvent event) {
        Projectile projectile = event.getEntity();
        if (!(projectile instanceof Arrow || projectile instanceof EnderPearl)
                || !(projectile.getShooter() instanceof Player player)) {
            return;
        }
        track(projectile, player.getUniqueId());

        if (!(projectile instanceof Arrow arrow)
                || !plugin.features().projectileTrails()) {
            return;
        }
        Cosmetic cosmetic = plugin.cosmetics().equipped(
                player, com.litebrawl.cosmetic.CosmeticType.PROJECTILE_TRAIL);
        if (cosmetic != null) {
            trailArrows.put(arrow.getUniqueId(),
                    new Trail(arrow, player.getUniqueId(), cosmetic));
        }
    }

    private void track(Projectile projectile, UUID shooterId) {
        UUID id = projectile.getUniqueId();
        projectiles.put(id, new TrackedProjectile(
                projectile, shooterId, System.currentTimeMillis()));
        projectilesByShooter.compute(shooterId, (ignored, ids) -> {
            Set<UUID> target = ids == null ? ConcurrentHashMap.newKeySet() : ids;
            target.add(id);
            return target;
        });
    }

    private void untrack(UUID projectileId) {
        TrackedProjectile tracked = projectiles.remove(projectileId);
        if (tracked == null) {
            return;
        }
        trailArrows.remove(projectileId);
        projectilesByShooter.computeIfPresent(tracked.shooterId(), (ignored, ids) -> {
            ids.remove(projectileId);
            return ids.isEmpty() ? null : ids;
        });
    }

    /** 清除指定玩家仍在飞行或插住的箭和珍珠。 */
    public void clearFor(UUID shooterId) {
        if (shooterId == null) {
            return;
        }
        Set<UUID> ids = projectilesByShooter.remove(shooterId);
        if (ids == null) {
            return;
        }
        for (UUID id : new ArrayList<>(ids)) {
            TrackedProjectile tracked = projectiles.remove(id);
            if (tracked == null) {
                continue;
            }
            trailArrows.remove(id);
            removeEntity(tracked.projectile());
        }
    }

    private void removeEntity(Entity entity) {
        if (entity == null || !entity.isValid()) {
            return;
        }
        if (PlatformScheduler.isFolia()) {
            PlatformScheduler.runEntity(plugin, entity, () -> {
                if (entity.isValid()) {
                    entity.remove();
                }
            });
        } else {
            entity.remove();
        }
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
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (plugin.game().isPlaying(player)
                && event.getItem().getItemStack().getType() == Material.ARROW) {
            event.setCancelled(true);
        }
    }

    private void scheduleRemoval(Entity entity) {
        long ticks = Math.max(1, plugin.settings().arrowGroundSeconds()) * 20L;
        PlatformScheduler.runAtLocationLater(plugin, entity.getLocation(), ticks, () -> {
            untrack(entity.getUniqueId());
            if (entity.isValid()) {
                entity.remove();
            }
        });
    }
}

package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.persistence.PersistentDataType;

import java.util.function.IntPredicate;

/**
 * 兼容旧版“珍珠越界”实验并恢复原版世界边界。
 *
 * <p>旧方案会把真实边界放大 128 格，再用 {@code PlayerMoveEvent} 拦截玩家。
 * 这样客户端看到的是放大的边界，服务器却按隐藏边界拦人，既容易误解，也会让
 * 珍珠进入边界外。这里不再扩大边界，只把旧配置留下的展开尺寸恢复回原尺寸。</p>
 */
public final class WorldBorderPearlService implements Listener {

    private static final double EPSILON = 1.0E-6D;
    private static final double BORDER_INSET = 1.0D;

    private final LiteBrawlPlugin plugin;
    private final NamespacedKey baseSizeKey;

    public WorldBorderPearlService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
        this.baseSizeKey = new NamespacedKey(plugin, "pearl_border_base_size");
    }

    /** 恢复到原版边界；重复调用是幂等的。 */
    public void apply(World world) {
        if (world == null) {
            return;
        }
        WorldBorder border = world.getWorldBorder();
        Double stored = world.getPersistentDataContainer().get(
                baseSizeKey, PersistentDataType.DOUBLE);
        if (stored == null) {
            return;
        }
        double base = stored;
        if (!Double.isFinite(base) || base < 1.0D) {
            world.getPersistentDataContainer().remove(baseSizeKey);
            return;
        }
        double current = border.getSize();
        double margin = Math.max(0.0D, plugin.settings().combatPearlBorderMargin());
        double restored = restoredSize(base, current, border.getMaxSize(), margin);
        if (restored > 0.0D && Math.abs(current - restored) > EPSILON) {
            border.setSize(restored, 0L);
            plugin.getLogger().info("已恢复旧版珍珠越界实验修改过的世界边界: "
                    + world.getName());
        }
        world.getPersistentDataContainer().remove(baseSizeKey);
    }

    /** 珍珠实际传送前兜底：即使服务端给出了边界外落点，也强制夹回边界内。 */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPearlTeleport(PlayerTeleportEvent event) {
        if (event.getCause() != PlayerTeleportEvent.TeleportCause.ENDER_PEARL) {
            return;
        }
        Location target = event.getTo();
        if (target == null || target.getWorld() == null) {
            return;
        }
        WorldBorder border = target.getWorld().getWorldBorder();
        Location center = border.getCenter();
        double half = insetHalfSize(border.getSize());
        double x = clampCoordinate(target.getX(), center.getX(), half);
        double z = clampCoordinate(target.getZ(), center.getZ(), half);
        if (Math.abs(x - target.getX()) <= EPSILON
                && Math.abs(z - target.getZ()) <= EPSILON) {
            return;
        }
        double safeY = safeDestinationY(target, x, z);
        event.setTo(new Location(target.getWorld(), x, safeY, z,
                target.getYaw(), target.getPitch()));
    }

    private static double safeDestinationY(Location target, double x, double z) {
        try {
            var world = target.getWorld();
            int blockX = (int) Math.floor(x);
            int blockZ = (int) Math.floor(z);
            return safeDestinationY(target.getY(), world.getMinHeight(),
                    world.getMaxHeight(), y -> world.getBlockAt(blockX, y, blockZ).isPassable()
                            && world.getBlockAt(blockX, y + 1, blockZ).isPassable());
        } catch (RuntimeException ex) {
            return target.getY();
        }
    }

    static double safeDestinationY(double targetY, int minHeight, int maxHeight,
                                   IntPredicate twoBlocksPassable) {
        int start = (int) Math.floor(targetY);
        start = Math.max(minHeight + 1, Math.min(maxHeight - 2, start));
        if (twoBlocksPassable.test(start)) {
            return targetY;
        }
        for (int y = start + 1; y <= maxHeight - 2; y++) {
            if (twoBlocksPassable.test(y)) {
                return y;
            }
        }
        for (int y = start - 1; y >= minHeight + 1; y--) {
            if (twoBlocksPassable.test(y)) {
                return y;
            }
        }
        return start;
    }

    static double insetHalfSize(double borderSize) {
        return Math.max(0.0D, borderSize / 2.0D - BORDER_INSET);
    }

    static double clampCoordinate(double value, double center, double halfSize) {
        double safe = Math.max(0.0D, halfSize);
        return Math.max(center - safe, Math.min(center + safe, value));
    }

    /** 只回滚旧方案留下的展开值，不覆盖管理员后来另行设置的新边界。 */
    static double restoredSize(double base, double current, double maxSize, double margin) {
        double legacyExpanded = Math.min(maxSize, Math.max(base, base + Math.max(0.0D, margin)));
        if (current > base + EPSILON && current <= legacyExpanded + EPSILON) {
            return base;
        }
        return current;
    }
}

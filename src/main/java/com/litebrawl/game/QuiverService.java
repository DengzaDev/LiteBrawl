package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 箭袋（quiver）机制。
 *
 * <p>箭仍然是真实物品，玩家射出一支后按固定间隔补回，补到上限为止。
 * 上限 = 配置的基础值 + 商店买的扩容（用掉一次死亡就清空，避免永久滚雪球）。</p>
 */
public final class QuiverService {

    private final LiteBrawlPlugin plugin;
    /** uuid -> 下一次补充的时间戳 */
    private final Map<UUID, Long> pending = new ConcurrentHashMap<>();
    private PlatformScheduler.Handle task;

    private record InventoryScan(int arrows, boolean canAccept) {
    }

    public QuiverService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        task = PlatformScheduler.runTimer(plugin, 20L, 20L, this::tick);
    }

    public void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        pending.clear();
    }

    /** 该玩家当前的箭袋上限。 */
    public int maxFor(Player player) {
        return plugin.settings().kitArrows()
                + plugin.profiles().get(player).quiverBonus()
                + (plugin.privateRooms() == null
                ? 0 : plugin.privateRooms().freeQuiverBonusFor(player));
    }

    public void resetBonus(UUID uuid) {
        if (plugin.features().permanentQuiver()) {
            return;
        }
        var profile = plugin.profiles().getIfLoaded(uuid);
        if (profile == null || profile.quiverBonus() == 0) {
            return;
        }
        profile.setQuiverBonus(0);
        plugin.profiles().saveAsync(profile);
    }

    /** 射出一支箭后登记补充。 */
    public void onArrowShot(Player player) {
        if (count(player) >= maxFor(player)) {
            return;
        }
        pending.putIfAbsent(player.getUniqueId(), System.currentTimeMillis() + plugin.settings().arrowRegenMillis());
    }

    public void clear(UUID uuid) {
        pending.remove(uuid);
    }

    private void tick() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, Long> entry : pending.entrySet()) {
            if (entry.getValue() > now) {
                continue;
            }
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null || !player.isOnline()) {
                pending.remove(entry.getKey(), entry.getValue());
                continue;
            }
            PlatformScheduler.runEntity(plugin, player, () -> refill(player));
        }
    }

    private void refill(Player player) {
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        Long due = pending.get(id);
        if (due == null || due > now) {
            return;
        }
        int max = maxFor(player);
        InventoryScan scan = scan(player);
        int have = scan.arrows();
        if (have >= max) {
            pending.remove(id, due);
            return;
        }
        if (!scan.canAccept()) {
            pending.replace(id, due, now + plugin.settings().arrowRegenMillis());
            return;
        }
        if (!player.getInventory().addItem(new ItemStack(Material.ARROW, 1)).isEmpty()) {
            pending.replace(id, due, now + plugin.settings().arrowRegenMillis());
            return;
        }
        if (have + 1 >= max) {
            pending.remove(id, due);
        } else {
            pending.replace(id, due, now + plugin.settings().arrowRegenMillis());
        }
    }

    public int count(Player player) {
        return scan(player).arrows();
    }

    /** 一次读取背包同时统计箭数与可接收空间，避免重复复制库存数组。 */
    private InventoryScan scan(Player player) {
        int total = 0;
        boolean canAccept = false;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack != null && stack.getType() == Material.ARROW) {
                total += stack.getAmount();
                if (stack.getAmount() < stack.getMaxStackSize()) {
                    canAccept = true;
                }
            } else if (stack == null || stack.getType() == Material.AIR) {
                canAccept = true;
            }
        }
        ItemStack offhand = player.getInventory().getItemInOffHand();
        if (offhand != null && offhand.getType() == Material.ARROW) {
            total += offhand.getAmount();
        }
        return new InventoryScan(total, canAccept);
    }
}

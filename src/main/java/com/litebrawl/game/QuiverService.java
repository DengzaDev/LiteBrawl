package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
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
 * 上限 = 配置的基础值 + 商店买的扩容。</p>
 *
 * <p>扩容是**已付费的解锁**，存在 {@link com.litebrawl.data.Profile} 里（重启不丢）。
 * 原来只存内存且每次死亡清空、不退钱，等于让玩家反复付费买同一格；现在死亡不清空，
 * 上限本身由 {@code kit.max-arrow-bonus} 封顶，不会无限滚雪球。</p>
 */
public final class QuiverService {

    private final LiteBrawlPlugin plugin;
    /** uuid -> 下一次补充的时间戳 */
    private final Map<UUID, Long> pending = new ConcurrentHashMap<>();

    private BukkitTask task;

    public QuiverService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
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
        return plugin.settings().kitArrows() + plugin.profiles().get(player).quiverBonus();
    }

    /**
     * 商店买「箭袋扩容」：写进玩家数据并异步保存。
     *
     * @return 新的上限；已经到顶返回 -1
     */
    public int upgrade(Player player) {
        var profile = plugin.profiles().get(player);
        int current = profile.quiverBonus();
        if (current >= plugin.settings().quiverMaxBonus()) {
            return -1;
        }
        int next = current + 1;
        profile.setQuiverBonus(next);
        plugin.profiles().saveAsync(profile);
        return plugin.settings().kitArrows() + next;
    }

    /**
     * 清零扩容。
     *
     * <p>保留这个方法给管理员/调试用，但死亡流程不再调用它：扩容是花硬币买下来的，
     * 死一次就吞掉且不退款会让玩家以为遇到 bug（见 D1）。</p>
     */
    public void resetBonus(UUID uuid) {
        Player player = Bukkit.getPlayer(uuid);
        if (player == null) {
            return;
        }
        var profile = plugin.profiles().get(player);
        if (profile.quiverBonus() == 0) {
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
        Iterator<Map.Entry<UUID, Long>> iterator = pending.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<UUID, Long> entry = iterator.next();
            if (entry.getValue() > now) {
                continue;
            }
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null || !player.isOnline()) {
                iterator.remove();
                continue;
            }
            int max = maxFor(player);
            int have = count(player);
            if (have >= max) {
                iterator.remove();
                continue;
            }
            player.getInventory().addItem(new ItemStack(Material.ARROW, 1));
            if (have + 1 >= max) {
                iterator.remove();
            } else {
                entry.setValue(now + plugin.settings().arrowRegenMillis());
            }
        }
    }

    public int count(Player player) {
        int total = 0;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (stack != null && stack.getType() == Material.ARROW) {
                total += stack.getAmount();
            }
        }
        ItemStack offhand = player.getInventory().getItemInOffHand();
        if (offhand != null && offhand.getType() == Material.ARROW) {
            total += offhand.getAmount();
        }
        return total;
    }
}

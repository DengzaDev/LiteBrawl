package com.litebrawl.listener;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.AuthMeCompat;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 玩家生命周期：进服、死亡、重生、右键开始。 */
public final class PlayerListener implements Listener {

    private final LiteBrawlPlugin plugin;
    private final Set<UUID> waitingAuth = ConcurrentHashMap.newKeySet();

    public PlayerListener(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        plugin.profiles().loadAsync(player);
        PlatformScheduler.runEntityLater(plugin, player, 5L, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (!AuthMeCompat.isAuthenticated(player)) {
                waitingAuth.add(player.getUniqueId());
                return;
            }
            finishJoin(player);
        });
    }

    private void finishJoin(Player player) {
        if (!player.isOnline()) {
            return;
        }
        if (plugin.profiles().isLoadFailed(player.getUniqueId())) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>玩家数据加载失败，资产已进入只读保护状态。</red> "
                            + "<gray>请稍后重试或联系管理员，当前不会保存空档案。</gray>");
        }
        plugin.game().prepareLobby(player);
        plugin.sidebar().update(player);
        plugin.display().refresh(player);
        plugin.bots().refreshVisibility(player);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onAuthMove(PlayerMoveEvent event) {
        if (waitingAuth.isEmpty()) {
            return;
        }
        Player player = event.getPlayer();
        if (waitingAuth.contains(player.getUniqueId())
                && AuthMeCompat.isAuthenticated(player)
                && waitingAuth.remove(player.getUniqueId())) {
            finishJoin(player);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        if (plugin.game().isPlaying(player)) {
            plugin.getLogger().info("玩家 " + player.getName() + " 在战场断开连接: reason="
                    + event.getReason() + ", world=" + player.getWorld().getName());
        }
        plugin.game().handleDisconnectKill(player);
        if (plugin.privateRooms() != null) {
            plugin.privateRooms().onQuit(player);
        }
        waitingAuth.remove(player.getUniqueId());
        plugin.game().quit(player);
        plugin.teams().quit(player);
        plugin.votes().remove(player.getUniqueId());
        plugin.sidebar().remove(player);
        plugin.profiles().unload(player);
    }

    /** 即死方块改由 LethalBlockService 轮询判定（站桩不移动时事件不会触发）。 */

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        plugin.game().handleDeath(event);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Location privateSpawn = plugin.privateRooms() == null
                ? null : plugin.privateRooms().respawnLocation(event.getPlayer());
        Location spawn = privateSpawn != null ? privateSpawn : plugin.maps().activeSpawn();
        if (spawn != null) {
            event.setRespawnLocation(spawn);
        }
        plugin.game().onRespawn(event.getPlayer());
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        Player joined = event.getPlayer();
        if (!AuthMeCompat.isAuthenticated(joined)) {
            event.setCancelled(true);
            return;
        }
        if (waitingAuth.remove(joined.getUniqueId())) {
            event.setCancelled(true);
            finishJoin(joined);
            return;
        }
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        ItemStack item = event.getItem();
        if (item == null) {
            return;
        }
        if (plugin.teams().isTeamItem(item)) {
            event.setCancelled(true);
            plugin.teams().openGui(event.getPlayer());
            return;
        }
        if (plugin.kits().isShopButton(item)) {
            event.setCancelled(true);
            plugin.shop().open(event.getPlayer());
            return;
        }
        if (plugin.kits().isCosmeticButton(item)) {
            event.setCancelled(true);
            plugin.cosmeticShop().open(event.getPlayer());
            return;
        }
        if (plugin.kits().isSettingsButton(item)) {
            event.setCancelled(true);
            plugin.settingsGui().open(event.getPlayer());
            return;
        }
        if (plugin.kits().isPersonalButton(item)) {
            event.setCancelled(true);
            plugin.personalGui().open(event.getPlayer());
            return;
        }
        if (plugin.kits().isLobbyButton(item)) {
            event.setCancelled(true);
            Player player = event.getPlayer();
            if (plugin.combatTag().inCombat(player)) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>战斗中无法返回大厅</red> <gray>(%seconds% 秒)</gray>",
                        "seconds", String.valueOf(plugin.combatTag().remainingSeconds(player)));
                return;
            }
            plugin.lobby().send(player);
            return;
        }
        if (!plugin.kits().isStartItem(item)) {
            return;
        }
        event.setCancelled(true);
        plugin.game().start(event.getPlayer());
    }
}

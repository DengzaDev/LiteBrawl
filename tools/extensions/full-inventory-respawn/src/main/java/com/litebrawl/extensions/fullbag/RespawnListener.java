package com.litebrawl.extensions.fullbag;

import com.litebrawl.api.event.LiteBrawlJoinEvent;
import com.litebrawl.util.Msg;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.EquipmentSlot;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 把扩展布局接到开局流程，并提供立即重生与重生后自动购买。 */
public final class RespawnListener implements Listener {

    private final FullInventoryRespawnExtension extension;
    private final Set<UUID> pendingRespawns = ConcurrentHashMap.newKeySet();
    private final Set<UUID> appliedThisRound = ConcurrentHashMap.newKeySet();
    private final Set<UUID> autoBuyDue = ConcurrentHashMap.newKeySet();
    private final Set<UUID> startPurchaseDone = ConcurrentHashMap.newKeySet();

    RespawnListener(FullInventoryRespawnExtension extension) {
        this.extension = extension;
    }

    /** 主插件在入场事件之后同步发放基础装备；下一 tick 再按完整背包位置重排。 */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onLiteBrawlJoin(LiteBrawlJoinEvent event) {
        if (event.isCancelled()) {
            return;
        }
        Player player = event.getPlayer();
        appliedThisRound.remove(player.getUniqueId());
        if (extension.autoBuy().timing(player) == AutoBuyService.Timing.ALWAYS) {
            buyForStartIfAlways(player, false);
        }
        // 主插件会在事件返回后才发装备和待发商品；这里同步结算可保证本次开局就能收到。
        buyIfDue(player);
        extension.runSync(() -> {
            applyRound(player);
        });
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        if (extension.autoBuy().timing(player) == AutoBuyService.Timing.AFTER_DEATH) {
            autoBuyDue.add(player.getUniqueId());
        }
        appliedThisRound.remove(player.getUniqueId());
        startPurchaseDone.remove(player.getUniqueId());
        if (!extension.config().getBoolean("immediate-respawn.enabled", true)) {
            return;
        }
        if (!pendingRespawns.add(player.getUniqueId())) {
            return;
        }
        extension.runSync(() -> {
            pendingRespawns.remove(player.getUniqueId());
            if (player.isOnline() && player.isDead()) {
                player.spigot().respawn();
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        if (!extension.config().getBoolean("auto-buy.enabled", false)) {
            return;
        }
        Player player = event.getPlayer();
        int delay = Math.max(0, Math.min(100,
                extension.config().getInt("auto-buy.delay-ticks", 0)));
        if (delay == 0) {
            buyIfDue(player);
            return;
        }
        extension.runSyncLater(delay, () -> {
            if (player.isOnline() && !player.isDead()) {
                buyIfDue(player);
            }
        });
    }

    /**
     * 私人房间开局没有公开的 LiteBrawlJoinEvent；玩家进入可行动状态后的首次移动
     * 再应用一次。每局只执行一次，避免战斗中用末影珍珠传送时重排背包。
     */
    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        if (event.getFrom().getBlockX() == event.getTo().getBlockX()
                && event.getFrom().getBlockY() == event.getTo().getBlockY()
                && event.getFrom().getBlockZ() == event.getTo().getBlockZ()) {
            return;
        }
        Player player = event.getPlayer();
        if (!extension.plugin().game().isPlaying(player)) {
            appliedThisRound.remove(player.getUniqueId());
            startPurchaseDone.remove(player.getUniqueId());
            return;
        }
        if (!appliedThisRound.contains(player.getUniqueId())) {
            applyRound(player);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        appliedThisRound.remove(event.getPlayer().getUniqueId());
        pendingRespawns.remove(event.getPlayer().getUniqueId());
        autoBuyDue.remove(event.getPlayer().getUniqueId());
        startPurchaseDone.remove(event.getPlayer().getUniqueId());
    }

    /** “总是购买”在点击开始物品时先于主插件开局结算。 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || event.getItem() == null
                || !extension.plugin().kits().isStartItem(event.getItem())
                || extension.plugin().game().isPlaying(event.getPlayer())) {
            return;
        }
        buyForStartIfAlways(event.getPlayer(), true);
    }

    /** 覆盖 /start；购买发生在命令执行和本次待发商品发放之前。 */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onStartCommand(PlayerCommandPreprocessEvent event) {
        String command = event.getMessage().trim().toLowerCase(java.util.Locale.ROOT);
        if (!command.equals("/start") && !command.startsWith("/start ")) {
            return;
        }
        Player player = event.getPlayer();
        if (!extension.plugin().game().isPlaying(player)) {
            buyForStartIfAlways(player, true);
        }
    }

    private void buyForStartIfAlways(Player player, boolean resetAttempt) {
        if (player == null
                || extension.autoBuy().timing(player) != AutoBuyService.Timing.ALWAYS) {
            return;
        }
        if (resetAttempt) {
            startPurchaseDone.remove(player.getUniqueId());
        }
        if (startPurchaseDone.add(player.getUniqueId())) {
            extension.autoBuy().purchaseBeforeStart(player);
        }
    }

    private void buyIfDue(Player player) {
        if (player != null && autoBuyDue.remove(player.getUniqueId())) {
            extension.autoBuy().purchaseAfterRespawn(player);
        }
    }

    private void applyRound(Player player) {
        if (!player.isOnline() || !extension.plugin().game().isPlaying(player)
                || !appliedThisRound.add(player.getUniqueId())) {
            return;
        }
        FullBagService.ApplyResult result = extension.layout().apply(player);
        if (result.dropped() > 0) {
            Msg.info(player, extension.plugin().settings().prefix(),
                    "<yellow>完整背包重排时有 %count% 组物品因背包已满而掉落。</yellow>",
                    "count", String.valueOf(result.dropped()));
        }
    }
}

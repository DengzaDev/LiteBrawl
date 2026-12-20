package com.litebrawl.game;

import com.destroystokyo.paper.event.player.PlayerArmorChangeEvent;
import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.PlatformScheduler;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 让隐身药水同时隐藏盔甲外观。
 *
 * <p>只发送客户端装备变更包，不修改玩家真实装备，因此盔甲防护、耐久和物品数据保持不变。</p>
 */
public final class InvisibilityArmorService implements Listener {

    private static final EquipmentSlot[] ARMOR_SLOTS = {
            EquipmentSlot.HEAD,
            EquipmentSlot.CHEST,
            EquipmentSlot.LEGS,
            EquipmentSlot.FEET
    };

    private final LiteBrawlPlugin plugin;
    private final Set<UUID> invisible = ConcurrentHashMap.newKeySet();

    public InvisibilityArmorService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPotionEffect(EntityPotionEffectEvent event) {
        if (!(event.getEntity() instanceof Player player)
                || !PotionEffectType.INVISIBILITY.equals(event.getModifiedType())) {
            return;
        }
        PlatformScheduler.runEntity(plugin, player, () -> sync(player));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onArmorChange(PlayerArmorChangeEvent event) {
        Player player = event.getPlayer();
        if (player.hasPotionEffect(PotionEffectType.INVISIBILITY)) {
            PlatformScheduler.runEntity(plugin, player, () -> sync(player));
        }
    }

    @EventHandler
    public void onTrack(PlayerTrackEntityEvent event) {
        if (!(event.getEntity() instanceof Player target)
                || !invisible.contains(target.getUniqueId())) {
            return;
        }
        Player viewer = event.getPlayer();
        PlatformScheduler.runEntity(plugin, viewer, () -> {
            if (viewer.isOnline() && invisible.contains(target.getUniqueId())) {
                viewer.sendEquipmentChange(target, emptyArmor());
            }
        });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        PlatformScheduler.runEntity(plugin, player, () -> sync(player));
    }

    @EventHandler
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        PlatformScheduler.runEntity(plugin, player, () -> sync(player));
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        PlatformScheduler.runEntity(plugin, player, () -> sync(player));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        invisible.remove(event.getPlayer().getUniqueId());
    }

    private void sync(Player player) {
        if (!player.isOnline()) {
            invisible.remove(player.getUniqueId());
            return;
        }
        UUID id = player.getUniqueId();
        if (player.hasPotionEffect(PotionEffectType.INVISIBILITY)) {
            invisible.add(id);
            sendArmor(player, emptyArmor());
            return;
        }
        if (invisible.remove(id)) {
            sendArmor(player, realArmor(player));
        }
    }

    private void sendArmor(Player target, Map<EquipmentSlot, ItemStack> equipment) {
        List<Player> viewers = new ArrayList<>(target.getWorld().getPlayers());
        viewers.remove(target);
        for (Player viewer : viewers) {
            PlatformScheduler.runEntity(plugin, viewer, () -> {
                if (viewer.isOnline()) {
                    viewer.sendEquipmentChange(target, equipment);
                }
            });
        }
    }

    private static Map<EquipmentSlot, ItemStack> emptyArmor() {
        Map<EquipmentSlot, ItemStack> equipment = new EnumMap<>(EquipmentSlot.class);
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            equipment.put(slot, ItemStack.empty());
        }
        return equipment;
    }

    private static Map<EquipmentSlot, ItemStack> realArmor(Player player) {
        Map<EquipmentSlot, ItemStack> equipment = new EnumMap<>(EquipmentSlot.class);
        for (EquipmentSlot slot : ARMOR_SLOTS) {
            ItemStack item = player.getEquipment() == null ? null : player.getEquipment().getItem(slot);
            equipment.put(slot, item == null || item.isEmpty() ? ItemStack.empty() : item.clone());
        }
        return equipment;
    }
}

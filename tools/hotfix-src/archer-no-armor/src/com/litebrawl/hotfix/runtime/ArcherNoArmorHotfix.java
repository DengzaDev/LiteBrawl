package com.litebrawl.hotfix.runtime;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.hotfix.HotfixModule;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Skeleton;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

/**
 * Runtime patch: keep LiteBrawl skeleton archers armor-free while preserving their bow.
 */
public final class ArcherNoArmorHotfix implements HotfixModule {

    private static final String BOT_TAG = "litebrawl:bot";

    private LiteBrawlPlugin plugin;
    private BukkitTask task;

    @Override
    public void enable(LiteBrawlPlugin plugin, FileConfiguration manifest) {
        this.plugin = plugin;
        stripArmor();
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::stripArmor, 10L, 10L);
        plugin.getLogger().info("热更新 archer-no-armor 已启用：骷髅弓箭手不穿护甲");
    }

    private void stripArmor() {
        if (plugin == null || plugin.bots() == null) {
            return;
        }
        ItemStack air = new ItemStack(Material.AIR);
        for (Entity entity : plugin.bots().entities()) {
            if (!(entity instanceof Skeleton skeleton)
                    || !skeleton.isValid()
                    || !skeleton.getScoreboardTags().contains(BOT_TAG)) {
                continue;
            }
            EntityEquipment equipment = skeleton.getEquipment();
            if (equipment == null) {
                continue;
            }
            equipment.setHelmet(air);
            equipment.setChestplate(air);
            equipment.setLeggings(air);
            equipment.setBoots(air);
        }
    }

    @Override
    public void disable() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }
}

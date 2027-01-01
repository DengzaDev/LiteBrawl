package com.litebrawl.listener;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.AuthMeCompat;
import com.litebrawl.combat.LegacyAttackSoundService;
import org.bukkit.Material;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.util.Vector;

/** 伤害归属与箭袋补充。 */
public final class CombatListener implements Listener {

    private final LiteBrawlPlugin plugin;

    public CombatListener(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    /** 击退倍率（config: combat.knockback-multiplier），1.0 = 原版力度。 */
    @EventHandler
    public void onVelocity(org.bukkit.event.player.PlayerVelocityEvent event) {
        double horizontal = plugin.settings().knockbackMultiplier();
        double vertical = plugin.settings().knockbackVerticalMultiplier();
        if (Math.abs(horizontal - 1.0D) < 0.001D
                && Math.abs(vertical - 1.0D) < 0.001D) {
            return;
        }
        Vector velocity = event.getVelocity();
        double[] scaled = scaleKnockback(velocity.getX(), velocity.getY(), velocity.getZ(),
                horizontal, vertical);
        event.setVelocity(new Vector(scaled[0], scaled[1], scaled[2]));
    }

    static double[] scaleKnockback(double x, double y, double z,
                                   double horizontal, double vertical) {
        return new double[]{x * horizontal, y * vertical, z * horizontal};
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) {
            return;
        }
        Player attacker = resolveAttacker(event.getDamager());
        if (attacker == null || attacker.getUniqueId().equals(victim.getUniqueId())) {
            return;
        }
        if (!AuthMeCompat.isAuthenticated(attacker)
                || !AuthMeCompat.isAuthenticated(victim)) {
            event.setCancelled(true);
            return;
        }
        // 大厅 / 非战场：只要有一方不在战场，就不允许互殴。
        // 原来这里只判断受害者，大厅玩家被打了会直接放行。
        if (!plugin.game().isPlaying(victim) || !plugin.game().isPlaying(attacker)) {
            event.setCancelled(true);
            return;
        }
        // 横扫之刃：禁止一次攻击打到旁边的人
        if (event.getCause() == org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK) {
            event.setCancelled(true);
            return;
        }
        // 暴击：Bukkit 没有暴击修饰符，只能按条件识别后把 1.5 倍加成还原掉
        if (isCritical(attacker)) {
            event.setDamage(event.getDamage() / 1.5D);
        }
        if (plugin.teams().sameTeam(attacker.getUniqueId(), victim.getUniqueId())
                && (plugin.privateRooms() == null
                || !plugin.privateRooms().allowsFriendlyFire(victim, attacker))) {
            event.setCancelled(true);
            return;
        }
        if (plugin.protection().isProtected(victim) || plugin.protection().isProtected(attacker)) {
            event.setCancelled(true);
            return;
        }
        if (plugin.privateRooms() != null) {
            double multiplier = plugin.privateRooms().damageMultiplierFor(victim);
            if (Math.abs(multiplier - 1.0D) >= 0.001D) {
                event.setDamage(event.getDamage() * multiplier);
            }
        }
    }

    /** 仅在伤害未被其他监听器取消后记账，致死一击最多按剩余生命计入战报。 */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEffectiveDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim) || !plugin.game().isPlaying(victim)) {
            return;
        }
        Player attacker = resolveAttacker(event.getDamager());
        if (attacker == null || attacker.getUniqueId().equals(victim.getUniqueId())
                || !plugin.game().isPlaying(attacker) || !attacker.getWorld().equals(victim.getWorld())) {
            return;
        }
        double damage = event.getFinalDamage();
        if (damage <= 0.0D || !Double.isFinite(damage)) {
            return;
        }
        if (event.getDamager() instanceof Player) {
            LegacyAttackSoundService.play(plugin, attacker, victim.getLocation());
        }
        if (!plugin.privateRooms().isInRoom(victim) && !plugin.privateRooms().isInRoom(attacker)) {
            plugin.matchSummary().damage(attacker.getUniqueId(), victim.getUniqueId(),
                    Math.min(damage, victim.getHealth()),
                    event.getDamager() instanceof Arrow arrow ? arrow.getUniqueId() : null);
        }
        plugin.combat().recordDamage(victim, attacker, damage);
        plugin.combatTag().tag(victim);
        plugin.combatTag().tag(attacker);
        plugin.cosmetics().playHitEffect(attacker, victim.getLocation());
    }

    /**
     * 是否满足原版暴击条件。
     *
     * <p>原版判定：下落中、不在载具、不在疾跑（疾跑是击退攻击）、未失明、攻击冷却已满。
     * 少一个条件就会把普通攻击误判成暴击、白扣三分之一伤害。</p>
     */
    private boolean isCritical(Player player) {
        return player.getFallDistance() > 0.0F
                && !player.isOnGround()
                && !player.isInsideVehicle()
                && !player.isSprinting()
                && player.getAttackCooldown() > 0.9F
                && !player.hasPotionEffect(org.bukkit.potion.PotionEffectType.BLINDNESS);
    }

    private Player resolveAttacker(Entity damager) {
        if (damager instanceof Player player) {
            return player;
        }
        if (damager instanceof Projectile projectile && projectile.getShooter() instanceof Player shooter) {
            return shooter;
        }
        return null;
    }

    @EventHandler(ignoreCancelled = true)
    public void onLaunch(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof Arrow arrow)) {
            return;
        }
        if (!(arrow.getShooter() instanceof Player player)) {
            return;
        }
        if (!AuthMeCompat.isAuthenticated(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onArrowLaunched(ProjectileLaunchEvent event) {
        if (!(event.getEntity() instanceof Arrow arrow) || !(arrow.getShooter() instanceof Player player)
                || !plugin.game().isPlaying(player)) {
            return;
        }
        if (!plugin.privateRooms().isInRoom(player)) {
            plugin.matchSummary().shoot(player.getUniqueId(), arrow.getUniqueId());
        }
        plugin.quivers().onArrowShot(player);
    }

    /** 箭袋满时不再拾取地上的箭，避免突破上限。 */
    @EventHandler(ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (event.getItem().getItemStack().getType() != Material.ARROW) {
            return;
        }
        if (!plugin.game().isPlaying(player)) {
            return;
        }
        if (plugin.quivers().count(player) >= plugin.quivers().maxFor(player)) {
            event.setCancelled(true);
        }
    }
}

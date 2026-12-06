package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.data.Profile;
import com.litebrawl.map.LiteMap;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.attribute.Attribute;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffect;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 一局的流程：进大厅、开始、死亡结算、重生。 */
public final class GameService {

    private final LiteBrawlPlugin plugin;
    private final Set<UUID> playing = ConcurrentHashMap.newKeySet();

    public GameService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean isPlaying(Player player) {
        return playing.contains(player.getUniqueId());
    }

    public void markPlaying(Player player) {
        playing.add(player.getUniqueId());
    }

    /** 回到大厅：清空状态、传送到地图出生点、发开始物品。 */
    public void prepareLobby(Player player) {
        playing.remove(player.getUniqueId());
        plugin.quivers().clear(player.getUniqueId());
        // 回大厅 = 任何进行中的观战/待观战/待自动再进场都作废。
        // 统一在这里收口，/spawn、返回大厅物品、切图、进服全走同一条路径（D6 的教训）。
        plugin.spectate().exitState(player.getUniqueId());

        if (player.getGameMode() == GameMode.SPECTATOR) {
            player.setGameMode(GameMode.SURVIVAL);
        }
        player.getInventory().clear();
        player.getInventory().setArmorContents(new ItemStack[]{null, null, null, null});
        player.getInventory().setItemInOffHand(null);
        player.setFireTicks(0);
        player.setFallDistance(0.0F);
        player.setFoodLevel(20);
        player.setSaturation(20.0F);
        player.setHealth(player.getMaxHealth());
        for (PotionEffect effect : player.getActivePotionEffects()) {
            player.removePotionEffect(effect.getType());
        }

        Location spawn = plugin.maps().activeSpawn();
        if (spawn != null) {
            player.teleportAsync(spawn);
        }
        plugin.kits().giveLobbyItems(player);
        applyAttackSpeed(player, false);
        plugin.protection().clear(player.getUniqueId());
    }

    /** 右键「开始」或 /start。 */
    public void start(Player player) {
        LiteMap map = plugin.maps().active().orElse(null);
        if (map == null) {
            plugin.messages().send(player, "game.no-map");
            return;
        }
        if (!map.hasSpawn()) {
            plugin.messages().send(player, "game.no-spawn");
            return;
        }
        if (map.spawnPoints().isEmpty()) {
            plugin.messages().send(player, "game.no-spawn-points");
            return;
        }

        Location target = plugin.maps().randomSpawn();
        if (target == null) {
            plugin.messages().send(player, "game.bad-spawn");
            return;
        }

        markPlaying(player);
        plugin.combat().clear(player.getUniqueId());
        plugin.quivers().clear(player.getUniqueId());
        // 手动「开始」是自动再进场与观战的终止条件：这两条状态必须先作废，
        // 否则延迟任务会在玩家已经进场后再传送一次。
        plugin.autoRespawn().cancel(player.getUniqueId());
        plugin.spectate().exitState(player.getUniqueId());
        // 观战者用 /start 直接进场时，必须先把模式改回生存，否则会以「隐形幽灵」进场
        if (player.getGameMode() == GameMode.SPECTATOR) {
            player.setGameMode(GameMode.SURVIVAL);
        }
        plugin.settlement().begin(player);
        player.closeInventory();
        player.setFireTicks(0);
        player.setFallDistance(0.0F);
        player.setFoodLevel(20);
        player.setSaturation(20.0F);
        player.setHealth(player.getMaxHealth());
        plugin.kits().giveKit(player);
        applyAttackSpeed(player, true);
        givePendingPurchases(player);
        player.teleportAsync(target);
        plugin.protection().protect(player);

        Msg.info(player, plugin.settings().prefix(), plugin.messages().text(player, "game.entered"));
    }

    /**
     * 攻击冷却开关。
     *
     * <p>原版 1.9+ 用 GENERIC_ATTACK_SPEED 控制两次满伤之间的间隔，
     * 把它拉到很高就是「没有攻击冷却」（1.8 手感）。</p>
     */
    private void applyAttackSpeed(Player player, boolean inBattle) {
        var attribute = player.getAttribute(Attribute.GENERIC_ATTACK_SPEED);
        if (attribute == null) {
            return;
        }
        boolean faster = inBattle && plugin.settings().combatNoAttackCooldown();
        attribute.setBaseValue(faster ? plugin.settings().combatAttackSpeed() : 4.0D);
    }

    /**
     * 把商店里买好、等着下场发放的东西放进背包。
     *
     * <p>取件与落库都在后台线程完成（R3），主线程只在最后把物品交到背包里，
     * 所以进战场不会被慢库按住。</p>
     */
    private void givePendingPurchases(Player player) {
        plugin.shop().consumePending(player, pending -> {
            for (ItemStack item : pending) {
                Map<Integer, ItemStack> leftover = player.getInventory().addItem(item);
                for (ItemStack rest : leftover.values()) {
                    player.getWorld().dropItemNaturally(player.getLocation(), rest);
                }
            }
            Msg.info(player, plugin.settings().prefix(), plugin.messages().text(player, "game.pending-delivered",
                    "count", String.valueOf(pending.size())));
        });
    }

    /** 死亡结算：奖励、死亡数、死亡信息。 */
    public void handleDeath(PlayerDeathEvent event) {
        Player victim = event.getEntity();
        Player killer = victim.getKiller();
        if (killer != null && killer.getUniqueId().equals(victim.getUniqueId())) {
            killer = null;
        }

        event.setKeepInventory(plugin.settings().keepInventory());
        event.getDrops().clear();
        event.setDroppedExp(0);

        try {
            handleDeathBody(event, victim, killer);
        } finally {
            // 死亡收尾：victim 不再算「在战场」。
            // 这条 remove 必须放在最后：观战与自动再进场要靠 isPlaying 判断
            // 「是不是死在战场上」（R4），中途摘掉会让大厅里的死亡也被当成战场死亡。
            playing.remove(victim.getUniqueId());
        }
    }

    /** 死亡结算的主体（{@link #handleDeath} 负责收尾时摘掉「在战场」标记）。 */
    private void handleDeathBody(PlayerDeathEvent event, Player victim, Player killer) {
        String distance = "-";
        if (killer != null && victim.getWorld().equals(killer.getWorld())) {
            distance = String.valueOf(Math.round(killer.getLocation().distance(victim.getLocation())));
        }

        String weaponKey = killer == null ? null
                : plugin.messages().weaponKey(killer.getInventory().getItemInMainHand().getType());

        if (killer != null) {
            // 外观文案是玩家/服主自己配的一句话，只有一份，按原样全服同一份
            String cosmetic = plugin.cosmetics().killMessage(killer);
            if (cosmetic != null) {
                event.deathMessage(Msg.mini(Msg.replace(cosmetic,
                        "killer", killer.getName(),
                        "victim", victim.getName(),
                        "distance", distance,
                        "weapon", plugin.messages().textFor(plugin.messages().catalog().defaultCode(), weaponKey))));
            } else {
                deathBroadcast(event, "msg.death.kill", weaponKey,
                        "killer", killer.getName(),
                        "victim", victim.getName(),
                        "distance", distance);
            }
            plugin.cosmetics().playKillEffect(killer, victim.getLocation());
        } else {
            String cosmetic = plugin.cosmetics().deathMessage(victim);
            if (cosmetic != null) {
                event.deathMessage(Msg.mini(Msg.replace(cosmetic, "victim", victim.getName())));
            } else {
                deathBroadcast(event, "msg.death.default", null, "victim", victim.getName());
            }
        }

        Profile victimProfile = plugin.profiles().get(victim);
        victimProfile.addDeaths(1);
        plugin.profiles().saveAsync(victimProfile);
        plugin.profiles().recordDeath(victimProfile);

        List<UUID> assists = plugin.combat().consumeAssists(victim, killer);
        plugin.quivers().clear(victim.getUniqueId());
        // 箭袋扩容不再随死亡清空：那是花硬币买的解锁，清了又不退款等于反复收费（D1）。

        // 赏金只在真的有击杀者时才「被领走」；没人杀（掉岩浆/摔死/被假人打死）时
        // 只清连杀、保留赏金，否则 claim 先把赏金摘掉却没人领取，玩家的悬赏凭空蒸发（D9）。
        long stolenBounty;
        if (killer != null && killer.isOnline()) {
            stolenBounty = plugin.bounty().claim(victim);
        } else {
            stolenBounty = 0L;
            plugin.bounty().clearStreak(victim.getUniqueId());
        }

        if (killer != null && killer.isOnline()) {
            Profile killerProfile = plugin.profiles().get(killer);
            int before = plugin.profiles().levelOf(killerProfile.getExperience());
            // 反刷分：短时间内反复杀同一个人，收益按 decay^n 递减
            double farmFactor = plugin.antiFarm().factor(killer, victim);
            long killCoins = Math.round(
                    plugin.boost().applyCoins(killer, plugin.settings().killCoins()) * farmFactor);
            long killExp = Math.round(
                    plugin.boost().applyExp(killer, plugin.settings().killExp()) * farmFactor);

            killerProfile.addKills(1);
            plugin.profiles().recordKill(killerProfile);
            killerProfile.addCoins(killCoins);
            killerProfile.addExperience(killExp);
            plugin.profiles().saveAsync(killerProfile);
            plugin.antiFarm().record(killer, victim);
            // 本局结算：击杀数与收入都记击杀者这一侧
            plugin.settlement().recordKill(killer);
            plugin.settlement().recordCoins(killer, killCoins);

            if (plugin.settings().killGoldenApples() > 0) {
                giveOrDrop(killer, new ItemStack(Material.GOLDEN_APPLE, plugin.settings().killGoldenApples()));
            }
            Msg.info(killer, plugin.settings().prefix(), plugin.messages().text(killer, "game.coins-gain",
                    "coins", String.valueOf(killCoins),
                    "exp", String.valueOf(killExp)));
            if (farmFactor < 0.999D) {
                Msg.info(killer, plugin.settings().prefix(), plugin.messages().text(killer, "game.farm-reduced",
                        "percent", String.valueOf(Math.round(farmFactor * 100))));
            }
            announceLevelUp(killer, before, plugin.profiles().levelOf(killerProfile.getExperience()));

            if (stolenBounty > 0L) {
                // 赏金同样要受反刷分约束：否则 A 杀 B 挂赏金 → B 杀 A 全额领走 → 循环，
                // 两个号能无限互刷。
                long paidBounty = Math.round(
                        plugin.boost().applyCoins(killer, stolenBounty) * farmFactor);
                killerProfile.addCoins(paidBounty);
                plugin.profiles().saveAsync(killerProfile);
                plugin.settlement().recordCoins(killer, paidBounty);
                plugin.messages().broadcast("bounty.announce.claim",
                        "killer", killer.getName(),
                        "victim", victim.getName(),
                        "amount", String.valueOf(paidBounty));
            }

            // 反复杀同一个人不涨连杀、不挂赏金：否则 A/B 互刷时连杀照涨，
            // 赏金循环就成立（赏金领取端已乘 farmFactor，这里把挂赏金的一端也堵上）
            if (farmFactor >= 0.999D) {
                long added = plugin.bounty().onKill(killer);
                if (added > 0L) {
                    plugin.messages().broadcast("bounty.announce.new",
                            "player", killer.getName(),
                            "streak", String.valueOf(plugin.bounty().streak(killer.getUniqueId())),
                            "bounty", String.valueOf(plugin.bounty().bounty(killer.getUniqueId())));
                }
            }

            int streak = plugin.bounty().streak(killer.getUniqueId());
            plugin.boost().onKillStreak(killer, streak);
            // 连杀阶梯（S1）：自己的计数器，和赏金的连杀解耦，所以关了赏金也有阶梯播报。
            // `killstreak.enabled` 与 messages.yml 的 `streak.every` **互斥**：
            // 开着 → 走阶梯（streak.every 不再生效）；关掉 → 退回旧行为
            //（每累计 streak.every 次击杀全服广播一次）。
            if (plugin.settings().killstreakEnabled()) {
                plugin.killstreak().onKill(killer);
            } else if (plugin.messages().streakEnabled()
                    && streak > 1
                    && streak % plugin.messages().streakEvery() == 0) {
                plugin.messages().broadcast("msg.streak.legacy",
                        "player", killer.getName(),
                        "streak", String.valueOf(streak));
            }
        }

        for (UUID id : assists) {
            Player assistant = Bukkit.getPlayer(id);
            if (assistant == null || !assistant.isOnline()) {
                continue;
            }
            Profile profile = plugin.profiles().get(assistant);
            int before = plugin.profiles().levelOf(profile.getExperience());
            // 助杀也要衰减：两人轮流打同一目标、互拿满额助杀，是另一条刷币路径
            double assistFactor = plugin.antiFarm().factor(assistant, victim);
            long assistCoins = Math.round(
                    plugin.boost().applyCoins(assistant, plugin.settings().assistCoins()) * assistFactor);
            long assistExp = Math.round(
                    plugin.boost().applyExp(assistant, plugin.settings().assistExp()) * assistFactor);
            profile.addAssists(1);
            profile.addCoins(assistCoins);
            profile.addExperience(assistExp);
            plugin.profiles().saveAsync(profile);
            plugin.settlement().recordCoins(assistant, assistCoins);

            Msg.info(assistant, plugin.settings().prefix(), plugin.messages().text(assistant, "game.assist-gain",
                    "coins", String.valueOf(assistCoins),
                    "exp", String.valueOf(assistExp)));
            announceLevelUp(assistant, before, plugin.profiles().levelOf(profile.getExperience()));
        }

        // ---------------- 一局闭环（S1 / S4 / M1 / M2） ----------------
        // 统计无论如何都要收尾：死亡发生在非地图世界（例如大厅 /kill）时也要把这条记录摘掉，
        // 但只有地图世界里才产生播报与传送副作用（D3 的口径）。
        RoundStats round = plugin.settlement().finish(victim);
        plugin.killstreak().onDeath(victim.getUniqueId());
        if (!plugin.maps().isMapWorld(victim.getWorld())) {
            return;
        }
        // 死后不再算「战斗中」：否则观战者 / 自动再进场的玩家会被 15 秒标记挡住 /spawn 与返回大厅
        plugin.combatTag().clear(victim.getUniqueId());
        plugin.settlement().report(victim, killer, round);
        if (plugin.spectate().offer(victim, killer)) {
            return; // 重生后会进观战，不再排自动再进场
        }
        if (plugin.autoRespawn().schedule(victim)) {
            Msg.info(victim, plugin.settings().prefix(), plugin.messages().text(victim, "respawn.auto-scheduled",
                    "seconds", String.valueOf(plugin.settings().respawnAutoDelaySeconds())));
        }
    }

    /** 重生：观战优先，否则回到地图出生点并整理成大厅状态。 */
    public void onRespawn(Player player) {
        // 重生点已由 PlayerRespawnEvent 设定，这里只补一次落地后的状态整理。
        Bukkit.getScheduler().runTask(plugin, () -> {
            // 观战必须在重生之后下一 tick 才能切模式（死亡界面里改会被服务端覆盖）
            if (plugin.spectate().activate(player)) {
                return;
            }
            prepareLobby(player);
        });
    }

    public void quit(Player player) {
        UUID id = player.getUniqueId();
        playing.remove(id);
        plugin.quivers().clear(id);
        plugin.combat().clear(id);
        // 按玩家维度的新状态同样要清（D6）：延迟任务、观战、连杀阶梯、本局统计
        plugin.autoRespawn().cancel(id);
        plugin.spectate().cancel(id);
        plugin.killstreak().clear(id);
        plugin.settlement().clear(id);
    }

    /**
     * 死亡播报：Bukkit 的 {@code deathMessage} 只有一份 Component，做不到按人切语言，
     * 所以清掉原生那条，**按每个观看者自己的语言**各发一条；控制台补一条默认语言的。
     *
     * <p>武器分类（近战/弓箭/药水）本身也要按观看者语言取词，所以它在循环里替换。</p>
     */
    private void deathBroadcast(PlayerDeathEvent event, String key, String weaponKey, String... placeholders) {
        event.deathMessage(null);
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            viewer.sendMessage(Msg.mini(deathLine(key, plugin.messages().code(viewer), weaponKey, placeholders)));
        }
        Bukkit.getConsoleSender().sendMessage(Msg.mini(deathLine(key,
                plugin.messages().catalog().defaultCode(), weaponKey, placeholders)));
    }

    private String deathLine(String key, String lang, String weaponKey, String... placeholders) {
        String text = plugin.messages().textFor(lang, key, placeholders);
        if (weaponKey != null) {
            text = Msg.replace(text, "weapon", plugin.messages().textFor(lang, weaponKey));
        }
        return text;
    }

    private void announceLevelUp(Player player, int before, int after) {
        if (after <= before) {
            return;
        }
        Msg.info(player, plugin.settings().prefix(), plugin.messages().text(player, "game.level-up",
                "before", String.valueOf(before), "after", String.valueOf(after)));
    }

    private void giveOrDrop(Player player, ItemStack stack) {
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack);
        for (ItemStack rest : leftover.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), rest);
        }
    }
}

package com.litebrawl.game;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.api.event.LiteBrawlJoinEvent;
import com.litebrawl.api.event.LiteBrawlKillEvent;
import com.litebrawl.compat.NoCheatPlusCompat;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.compat.AuthMeCompat;
import com.litebrawl.compat.GrimCompat;
import com.litebrawl.data.Profile;
import com.litebrawl.map.LiteMap;
import com.litebrawl.util.AttributeCompat;
import com.litebrawl.util.Msg;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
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
    private final Set<UUID> queuedNextMap = ConcurrentHashMap.newKeySet();
    private boolean startingQueued;

    public GameService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean isPlaying(Player player) {
        return playing.contains(player.getUniqueId());
    }

    public void markPlaying(Player player) {
        playing.add(player.getUniqueId());
        queuedNextMap.remove(player.getUniqueId());
    }

    /** 回到大厅：清空状态、传送到地图出生点、发开始物品。 */
    public void prepareLobby(Player player) {
        prepareLobby(player, true);
    }

    /** 回到当前私人房间自己的大厅，不移除房间成员身份。 */
    public void enterPrivateLobby(Player player) {
        prepareLobby(player, false);
        boolean freeShop = plugin.privateRooms() != null
                && plugin.privateRooms().freeShopFor(player);
        Msg.info(player, plugin.settings().prefix(),
                freeShop
                        ? "<green>已回到私人房间大厅。</green> <gray>可用 </gray><white>/shop</white>"
                        + "<gray> 免费购买道具，或用 </gray><white>/private settings</white>"
                        + "<gray> 调整房间规则。</gray>"
                        : "<green>已回到私人房间大厅。</green> <gray>可用 </gray><white>/shop</white>"
                        + "<gray> 打开正常商店，或用 </gray><white>/private settings</white>"
                        + "<gray> 调整房间规则。</gray>");
    }

    private void prepareLobby(Player player, boolean leavePrivateRoom) {
        if (leavePrivateRoom && plugin.privateRooms() != null) {
            plugin.privateRooms().onPlayerLeft(player);
        }
        playing.remove(player.getUniqueId());
        NoCheatPlusCompat.setCombat(player, false);
        plugin.quivers().clear(player.getUniqueId());
        plugin.arrows().clearFor(player.getUniqueId());

        enterAdventureMode(player);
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

        Location spawn = leavePrivateRoom
                ? plugin.maps().activeSpawn()
                : (plugin.privateRooms() == null ? null : plugin.privateRooms().lobbyLocation(player));
        if (spawn != null) {
            GrimCompat.teleport(plugin, player, spawn, null);
        }
        plugin.kits().giveLobbyItems(player);
        applyAttackSpeed(player, false);
        plugin.protection().clear(player.getUniqueId());
    }

    /** 右键「开始」或 /start。 */
    public void start(Player player) {
        if (isPlaying(player)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<yellow>你已经在战场中，不能重复开局。</yellow>");
            return;
        }
        if (!AuthMeCompat.isAuthenticated(player)) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>请先完成 AuthMe 登录，再进行游戏操作。</red>");
            return;
        }
        if (plugin.privateRooms() != null && plugin.privateRooms().isInRoom(player)) {
            var room = plugin.privateRooms().roomOf(player.getUniqueId());
            if (room != null && room.roundRunning()) {
                Msg.info(player, plugin.settings().prefix(),
                        "<yellow>当前回合正在进行，请观战或等待回合结束。</yellow>");
            } else if (!plugin.privateRooms().toggleReady(player)) {
                Msg.info(player, plugin.settings().prefix(),
                        "<red>战斗中或回合启动时无法切换准备状态。</red>");
            }
            return;
        }
        if (!startingQueued && plugin.rotation().joinLocked()) {
            boolean added = queuedNextMap.add(player.getUniqueId());
            Msg.info(player, plugin.settings().prefix(), added
                    ? "<yellow>即将换图，已为你预约下一张地图。</yellow> <gray>切换后会自动进入战场。</gray>"
                    : "<gray>你已经在下一张地图的预约队列中。</gray>");
            return;
        }
        plugin.profiles().get(player);
        if (!plugin.profiles().isAvailable(player.getUniqueId())) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>玩家数据尚未成功加载，暂时不能进入战场，请稍后重试。</red>");
            return;
        }
        LiteMap map = plugin.maps().active().orElse(null);
        if (map == null) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>当前服务器还没有激活的地图，请管理员使用 </red><white>/maps create <目录> <显示名></white>");
            return;
        }
        if (!map.hasSpawn()) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>地图出生点尚未设置，请管理员使用 </red><white>/map setspawn</white>");
            return;
        }
        if (map.spawnPoints().isEmpty()) {
            Msg.info(player, plugin.settings().prefix(),
                    "<red>地图还没有扫描出生方块，请管理员使用 </red><white>/map scan</white>");
            return;
        }

        Location target = plugin.maps().randomSpawn();
        if (target == null) {
            Msg.info(player, plugin.settings().prefix(), "<red>出生点无效，世界可能未加载。</red>");
            return;
        }
        LiteBrawlJoinEvent joinEvent = new LiteBrawlJoinEvent(plugin, player, map);
        plugin.callApiEvent(joinEvent);
        if (joinEvent.isCancelled()) {
            Msg.info(player, plugin.settings().prefix(), "<red>本次入场被其他插件取消。</red>");
            return;
        }
        markPlaying(player);
        enterAdventureMode(player);
        plugin.combat().clear(player.getUniqueId());
        plugin.quivers().clear(player.getUniqueId());
        player.closeInventory();
        player.setFireTicks(0);
        player.setFallDistance(0.0F);
        player.setFoodLevel(20);
        player.setSaturation(20.0F);
        player.setHealth(player.getMaxHealth());
        plugin.kits().giveKit(player);
        applyAttackSpeed(player, true);
        player.resetCooldown();
        NoCheatPlusCompat.setCombat(player, plugin.settings().compatibilityNoCheatPlus());
        givePendingPurchases(player);
        GrimCompat.teleport(plugin, player, target, null);
        plugin.cosmetics().playSpawnEffect(player, target);
        plugin.protection().protect(player);
        if (plugin.matchSummary() != null) {
            // 本局第一个进场的人开启统计（换图时会由 afterMapSwitch 结算并清空）
            if (!plugin.matchSummary().isActive()) {
                plugin.matchSummary().start(plugin.maps().active()
                        .map(com.litebrawl.map.LiteMap::displayName).orElse(""));
            }
        }

        Msg.info(player, plugin.settings().prefix(),
                "<green>已投入战场</green> <dark_gray>·</dark_gray> <gray>祝你活久一点。</gray>");
    }

    /** 进入克隆出来的私人房间世界。 */
    public boolean startPrivateRoom(Player player, Location target) {
        if (player == null || target == null || target.getWorld() == null
                || !AuthMeCompat.isAuthenticated(player)
                || !plugin.profiles().isAvailable(player.getUniqueId())) {
            return false;
        }
        markPlaying(player);
        enterAdventureMode(player);
        plugin.combat().clear(player.getUniqueId());
        plugin.quivers().clear(player.getUniqueId());
        player.closeInventory();
        player.setFireTicks(0);
        player.setFallDistance(0.0F);
        player.setFoodLevel(20);
        player.setSaturation(20.0F);
        player.setHealth(player.getMaxHealth());
        plugin.kits().giveKit(player);
        applyAttackSpeed(player, true);
        player.resetCooldown();
        NoCheatPlusCompat.setCombat(player, plugin.settings().compatibilityNoCheatPlus());
        givePendingPurchases(player);
        GrimCompat.teleport(plugin, player, target, null);
        plugin.cosmetics().playSpawnEffect(player, target);
        plugin.protection().protect(player);
        Msg.info(player, plugin.settings().prefix(),
                "<green>已进入私人房间</green> <dark_gray>·</dark_gray> <gray>当前世界与公共战场隔离。</gray>");
        return true;
    }

    /**
     * 攻击冷却开关。
     *
     * <p>原版 1.9+ 用 GENERIC_ATTACK_SPEED 控制两次满伤之间的间隔，
     * 把它拉到很高就是「没有攻击冷却」（1.8 手感）。</p>
     */
    private void applyAttackSpeed(Player player, boolean inBattle) {
        var attribute = player.getAttribute(AttributeCompat.attackSpeed());
        if (attribute == null) {
            return;
        }
        boolean faster = inBattle && plugin.settings().combatNoAttackCooldown();
        attribute.setBaseValue(faster ? plugin.settings().combatAttackSpeed() : 4.0D);
    }

    /** 进入任何正式大厅/战场状态时，彻底退出建造模式和客户端飞行。 */
    private void enterAdventureMode(Player player) {
        plugin.buildMode().disable(player.getUniqueId());
        if (player.getGameMode() != GameMode.ADVENTURE) {
            player.setGameMode(GameMode.ADVENTURE);
        }
        player.setAllowFlight(false);
        player.setFlying(false);
    }

    /** 把商店里买好、等着下场发放的东西放进背包。 */
    private void givePendingPurchases(Player player) {
        if (plugin.privateRooms() != null && plugin.privateRooms().isInRoom(player)) {
            java.util.List<ItemStack> roomItems = plugin.privateRooms().drainFreeItems(player);
            int delivered = 0;
            int kept = 0;
            for (ItemStack item : roomItems) {
                Map<Integer, ItemStack> leftover = player.getInventory().addItem(item);
                if (leftover.isEmpty()) {
                    delivered++;
                    continue;
                }
                int leftoverAmount = leftover.values().stream()
                        .mapToInt(ItemStack::getAmount).sum();
                if (leftoverAmount < item.getAmount()) {
                    delivered++;
                }
                for (ItemStack rest : leftover.values()) {
                    if (plugin.privateRooms().addFreeItem(player, rest)) {
                        kept++;
                    } else {
                        player.getWorld().dropItemNaturally(player.getLocation(), rest);
                    }
                }
            }
            if (!roomItems.isEmpty()) {
                Msg.info(player, plugin.settings().prefix(),
                        kept > 0
                                ? "<green>已发放 %count% 件房间道具，另有 %kept% 件已放回房间队列。</green>"
                                : "<green>已发放私人房间免费购买的 %count% 件道具。</green>",
                        "count", String.valueOf(delivered),
                        "kept", String.valueOf(kept));
            }
        }
        java.util.List<ItemStack> pending = plugin.shop().pendingItems(player);
        if (pending.isEmpty()) {
            return;
        }
        for (ItemStack item : pending) {
            Map<Integer, ItemStack> leftover = player.getInventory().addItem(item);
            for (ItemStack rest : leftover.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), rest);
            }
        }
        plugin.shop().clearPending(player);
        Msg.info(player, plugin.settings().prefix(),
                "<green>已发放 %count% 件商店购买的道具。</green>",
                "count", String.valueOf(pending.size()));
    }

    /** 死亡结算：奖励、死亡数、死亡信息。 */
    public void handleDeath(PlayerDeathEvent event) {
        Player victim = event.getEntity();
        plugin.arrows().clearFor(victim.getUniqueId());
        Player killer = victim.getKiller();
        if (killer != null && killer.getUniqueId().equals(victim.getUniqueId())) {
            killer = null;
        }

        event.setKeepInventory(plugin.settings().keepInventory());
        event.getDrops().clear();
        event.setDroppedExp(0);
        if (plugin.privateRooms() != null && plugin.privateRooms().isInRoom(victim)) {
            handlePrivateRoomDeath(event, victim, killer);
            scheduleImmediateRespawn(victim);
            return;
        }

        String distance = "-";
        if (killer != null && victim.getWorld().equals(killer.getWorld())) {
            distance = String.valueOf(Math.round(killer.getLocation().distance(victim.getLocation())));
        }
        String weapon = killer == null ? "-" : plugin.messages().weaponName(
                killer.getInventory().getItemInMainHand().getType());

        Component deathNotice;
        if (killer != null) {
            String template = plugin.cosmetics().killMessage(killer);
            if (template == null) {
                template = plugin.messages().killMessage();
            }
            deathNotice = Msg.mini(Msg.replace(template,
                    "killer", killer.getName(),
                    "victim", victim.getName(),
                    "distance", distance,
                    "weapon", weapon));
            plugin.cosmetics().playKillEffect(killer, victim.getLocation());
        } else {
            String template = plugin.cosmetics().deathMessage(victim);
            if (template == null) {
                template = plugin.messages().deathMessage();
            }
            deathNotice = Msg.mini(Msg.replace(template, "victim", victim.getName()));
        }
        event.deathMessage(null);
        plugin.roomMessages().sendToChannel(victim, deathNotice);
        plugin.cosmetics().playDeathEffect(victim, victim.getLocation());

        Profile victimProfile = plugin.profiles().get(victim);
        if (plugin.matchSummary() != null) {
            plugin.matchSummary().recordDeath(victim.getUniqueId());
        }
        // 假人属于陪练，不参与 PvP 战绩：被假人击杀不增加死亡数，避免拉低 KD。
        if (!plugin.bots().isBotDamage(victim.getLastDamageCause())) {
            victimProfile.addDeaths(1);
            plugin.profiles().saveAsync(victimProfile);
            plugin.profiles().recordDeath(victimProfile);
        }

        List<UUID> assists = plugin.combat().consumeAssists(victim, killer);
        playing.remove(victim.getUniqueId());
        plugin.quivers().clear(victim.getUniqueId());
        plugin.quivers().resetBonus(victim.getUniqueId());
        long stolenBounty = plugin.bounty().claim(victim);
        long eventCoins = 0L;
        long eventExp = 0L;
        long eventBounty = 0L;

        if (killer != null && killer.isOnline()) {
            Profile killerProfile = plugin.profiles().get(killer);
            int before = plugin.profiles().levelOf(killerProfile.getExperience());
            // 反刷分：短时间内反复杀同一个人，收益按 decay^n 递减
            double farmFactor = plugin.antiFarm().factor(killer, victim);
            if (farmFactor < 0.999D && plugin.moderation() != null) {
                plugin.moderation().flag("FARM", killer.getName(),
                        "反复击杀 " + victim.getName() + "，本次收益系数 "
                                + String.format(java.util.Locale.ROOT, "%.2f", farmFactor));
            }
            long killCoins = Math.round(
                    plugin.boost().applyCoins(killer, plugin.settings().killCoins()) * farmFactor);
            long killExp = Math.round(
                    plugin.boost().applyExp(killer, plugin.settings().killExp()) * farmFactor);
            eventCoins = killCoins;
            eventExp = killExp;

            killerProfile.addKills(1);
            if (plugin.matchSummary() != null) {
                plugin.matchSummary().recordKill(killer.getUniqueId());
            }
            plugin.progression().recordKill(killer, false);
            plugin.profiles().recordKill(killerProfile);
            killerProfile.addCoins(killCoins);
            killerProfile.addExperience(killExp);
            plugin.profiles().saveAsync(killerProfile);
            plugin.antiFarm().record(killer, victim);

            if (plugin.settings().killGoldenApples() > 0) {
                giveOrDrop(killer, new ItemStack(Material.GOLDEN_APPLE, plugin.settings().killGoldenApples()));
            }
            Msg.info(killer, plugin.settings().prefix(),
                    "<green>+%coins% 硬币</green> <dark_gray>·</dark_gray> <aqua>+%exp% 经验</aqua>",
                    "coins", String.valueOf(killCoins),
                    "exp", String.valueOf(killExp));
            if (farmFactor < 0.999D) {
                Msg.info(killer, plugin.settings().prefix(),
                        "<gray>重复击杀同一玩家，本次收益按</gray> <yellow>%percent%%</yellow> <gray>结算</gray>",
                        "percent", String.valueOf(Math.round(farmFactor * 100)));
            }
            announceLevelUp(killer, before, plugin.profiles().levelOf(killerProfile.getExperience()));

            if (stolenBounty > 0L) {
                // 赏金同样要受反刷分约束：否则 A 杀 B 挂赏金 → B 杀 A 全额领走 → 循环，
                // 两个号能无限互刷。
                long paidBounty = Math.round(
                        plugin.boost().applyCoins(killer, stolenBounty) * farmFactor);
                eventBounty = paidBounty;
                killerProfile.addCoins(paidBounty);
                plugin.profiles().saveAsync(killerProfile);
                broadcastPublic(plugin.settings().bountyAnnounceClaim(),
                        "killer", killer.getName(),
                        "victim", victim.getName(),
                        "amount", String.valueOf(paidBounty));
            }

            // 反复杀同一个人不涨连杀、不挂赏金：否则 A/B 互刷时连杀照涨，
            // 赏金循环就成立（赏金领取端已乘 farmFactor，这里把挂赏金的一端也堵上）
            if (farmFactor >= 0.999D) {
                long added = plugin.bounty().onKill(killer);
                if (added > 0L) {
                    broadcastPublic(plugin.settings().bountyAnnounceNew(),
                            "player", killer.getName(),
                            "streak", String.valueOf(plugin.bounty().streak(killer.getUniqueId())),
                            "bounty", String.valueOf(plugin.bounty().bounty(killer.getUniqueId())));
                }
            }

            int streak = plugin.bounty().streak(killer.getUniqueId());
            plugin.boost().onKillStreak(killer, streak);
            if (plugin.messages().streakEnabled()
                    && streak > 1
                    && streak % plugin.messages().streakEvery() == 0) {
                broadcastPublic(plugin.messages().streakMessage(),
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

            Msg.info(assistant, plugin.settings().prefix(),
                    "<gray>助杀</gray> <green>+%coins% 硬币</green> <dark_gray>·</dark_gray> <aqua>+%exp% 经验</aqua>",
                    "coins", String.valueOf(assistCoins),
                    "exp", String.valueOf(assistExp));
            announceLevelUp(assistant, before, plugin.profiles().levelOf(profile.getExperience()));
        }
        plugin.callApiEvent(new LiteBrawlKillEvent(
                plugin, killer, victim, eventCoins, eventExp, eventBounty, assists));
        scheduleImmediateRespawn(victim);
    }

    /**
     * 战斗中掉线：把击杀、收益、赏金和连杀记给最近造成伤害的玩家。
     */
    public void handleDisconnectKill(Player victim) {
        if (plugin.privateRooms() != null && plugin.privateRooms().isInRoom(victim)) {
            plugin.privateRooms().handleDisconnect(victim);
            playing.remove(victim.getUniqueId());
            plugin.quivers().clear(victim.getUniqueId());
            plugin.quivers().resetBonus(victim.getUniqueId());
            plugin.combatTag().clear(victim.getUniqueId());
            return;
        }
        if (!plugin.settings().combatDisconnectKillCredit()
                || !isPlaying(victim)
                || !plugin.maps().isManagedWorld(victim.getWorld())) {
            return;
        }
        UUID attackerId = plugin.combat().lastAttacker(victim.getUniqueId());
        Player killer = attackerId == null ? null : Bukkit.getPlayer(attackerId);
        if (killer == null || !killer.isOnline()
                || killer.getUniqueId().equals(victim.getUniqueId())
                || !isPlaying(killer)) {
            plugin.combat().clear(victim.getUniqueId());
            return;
        }

        String template = plugin.cosmetics().killMessage(killer);
        if (template == null) {
            template = plugin.messages().killMessage();
        }
        broadcastFor(victim, Msg.replace(template,
                "killer", killer.getName(),
                "victim", victim.getName(),
                "distance", "-",
                "weapon", "掉线"));

        Profile victimProfile = plugin.profiles().get(victim);
        victimProfile.addDeaths(1);
        plugin.profiles().saveAsync(victimProfile);
        plugin.profiles().recordDeath(victimProfile);

        List<UUID> assists = plugin.combat().consumeAssists(victim, killer);
        playing.remove(victim.getUniqueId());
        plugin.quivers().clear(victim.getUniqueId());
        plugin.quivers().resetBonus(victim.getUniqueId());
        plugin.combatTag().clear(victim.getUniqueId());
        long stolenBounty = plugin.bounty().claim(victim);

        long eventCoins = 0L;
        long eventExp = 0L;
        long eventBounty = 0L;
        Profile killerProfile = plugin.profiles().get(killer);
        int before = plugin.profiles().levelOf(killerProfile.getExperience());
        double farmFactor = plugin.antiFarm().factor(killer, victim);
        long killCoins = Math.round(
                plugin.boost().applyCoins(killer, plugin.settings().killCoins()) * farmFactor);
        long killExp = Math.round(
                plugin.boost().applyExp(killer, plugin.settings().killExp()) * farmFactor);
        eventCoins = killCoins;
        eventExp = killExp;

        killerProfile.addKills(1);
        plugin.progression().recordKill(killer, false);
        plugin.profiles().recordKill(killerProfile);
        killerProfile.addCoins(killCoins);
        killerProfile.addExperience(killExp);
        plugin.profiles().saveAsync(killerProfile);
        plugin.antiFarm().record(killer, victim);

        int after = plugin.profiles().levelOf(killerProfile.getExperience());
        int goldenApples = plugin.settings().killGoldenApples();
        PlatformScheduler.runEntity(plugin, killer, () -> {
            if (!killer.isOnline()) {
                return;
            }
            if (goldenApples > 0) {
                giveOrDrop(killer, new ItemStack(Material.GOLDEN_APPLE, goldenApples));
            }
            Msg.info(killer, plugin.settings().prefix(),
                    "<green>+%coins% 硬币</green> <dark_gray>·</dark_gray> <aqua>+%exp% 经验</aqua> <gray>（掉线击杀）</gray>",
                    "coins", String.valueOf(killCoins),
                    "exp", String.valueOf(killExp));
            if (farmFactor < 0.999D) {
                Msg.info(killer, plugin.settings().prefix(),
                        "<gray>重复击杀同一玩家，本次收益按</gray> <yellow>%percent%%</yellow> <gray>结算</gray>",
                        "percent", String.valueOf(Math.round(farmFactor * 100)));
            }
            announceLevelUp(killer, before, after);
        });

        if (stolenBounty > 0L) {
            long paidBounty = Math.round(
                    plugin.boost().applyCoins(killer, stolenBounty) * farmFactor);
            eventBounty = paidBounty;
            killerProfile.addCoins(paidBounty);
            plugin.profiles().saveAsync(killerProfile);
            broadcastFor(victim, plugin.settings().bountyAnnounceClaim(),
                    "killer", killer.getName(),
                    "victim", victim.getName(),
                    "amount", String.valueOf(paidBounty));
        }
        if (farmFactor >= 0.999D) {
            long added = plugin.bounty().onKill(killer);
            if (added > 0L) {
                broadcastFor(victim, plugin.settings().bountyAnnounceNew(),
                        "player", killer.getName(),
                        "streak", String.valueOf(plugin.bounty().streak(killer.getUniqueId())),
                        "bounty", String.valueOf(plugin.bounty().bounty(killer.getUniqueId())));
            }
        }
        int streak = plugin.bounty().streak(killer.getUniqueId());
        plugin.boost().onKillStreak(killer, streak);
        if (plugin.messages().streakEnabled()
                && streak > 1
                && streak % plugin.messages().streakEvery() == 0) {
            broadcastFor(victim, plugin.messages().streakMessage(),
                    "player", killer.getName(),
                    "streak", String.valueOf(streak));
        }

        for (UUID id : assists) {
            Player assistant = Bukkit.getPlayer(id);
            if (assistant == null || !assistant.isOnline()) {
                continue;
            }
            Profile profile = plugin.profiles().get(assistant);
            int assistantBefore = plugin.profiles().levelOf(profile.getExperience());
            double assistFactor = plugin.antiFarm().factor(assistant, victim);
            long assistCoins = Math.round(
                    plugin.boost().applyCoins(assistant, plugin.settings().assistCoins()) * assistFactor);
            long assistExp = Math.round(
                    plugin.boost().applyExp(assistant, plugin.settings().assistExp()) * assistFactor);
            profile.addAssists(1);
            profile.addCoins(assistCoins);
            profile.addExperience(assistExp);
            plugin.profiles().saveAsync(profile);
            int assistantAfter = plugin.profiles().levelOf(profile.getExperience());
            PlatformScheduler.runEntity(plugin, assistant, () -> {
                if (!assistant.isOnline()) {
                    return;
                }
                Msg.info(assistant, plugin.settings().prefix(),
                        "<gray>助杀</gray> <green>+%coins% 硬币</green> <dark_gray>·</dark_gray> <aqua>+%exp% 经验</aqua>",
                        "coins", String.valueOf(assistCoins),
                        "exp", String.valueOf(assistExp));
                announceLevelUp(assistant, assistantBefore, assistantAfter);
            });
        }
        plugin.callApiEvent(new LiteBrawlKillEvent(
                plugin, killer, victim, eventCoins, eventExp, eventBounty, assists));
    }

    /**
     * 下一 tick 由服务端触发重生，跳过死亡界面。
     *
     * <p>放到下一 tick 是为了等死亡事件和结算全部结束；仍然检查
     * {@link Player#isDead()}，所以被其他插件取消的死亡不会被误重生。</p>
     */
    private void scheduleImmediateRespawn(Player player) {
        boolean immediate = plugin.privateRooms() == null
                ? plugin.settings().immediateRespawn()
                : plugin.privateRooms().immediateRespawnFor(player);
        if (!immediate) {
            return;
        }
        PlatformScheduler.runEntity(plugin, player, () -> {
            if (player.isOnline() && player.isDead()) {
                player.spigot().respawn();
            }
        });
    }

    /** 重生：回到地图出生点，然后回大厅状态。 */
    public void onRespawn(Player player) {
        plugin.callApiEvent(new com.litebrawl.api.event.LiteBrawlRespawnEvent(plugin, player));
        // 重生点已由 PlayerRespawnEvent 设定，这里只补一次落地后的状态整理。
        PlatformScheduler.runEntity(plugin, player, () -> {
            if (plugin.privateRooms() != null
                    && plugin.privateRooms().isRoundSpectator(player)) {
                plugin.privateRooms().enterRoundSpectator(player);
                return;
            }
            Location privateTarget = plugin.privateRooms() == null
                    ? null : plugin.privateRooms().respawnLocation(player);
            if (privateTarget != null) {
                enterPrivateLobby(player);
                return;
            }
            prepareLobby(player);
        });
    }

    /** 私人房间死亡：保留战斗流程，但不产生公共战绩、经济、赏金和房间外传送。 */
    private void handlePrivateRoomDeath(PlayerDeathEvent event, Player victim, Player killer) {
        String distance = "-";
        if (killer != null && victim.getWorld().equals(killer.getWorld())) {
            distance = String.valueOf(Math.round(killer.getLocation().distance(victim.getLocation())));
        }
        String weapon = killer == null ? "-" : plugin.messages().weaponName(
                killer.getInventory().getItemInMainHand().getType());
        Component deathNotice;
        if (killer != null) {
            String template = plugin.cosmetics().killMessage(killer);
            if (template == null) {
                template = plugin.messages().killMessage();
            }
            deathNotice = Msg.mini(Msg.replace(template,
                    "killer", killer.getName(),
                    "victim", victim.getName(),
                    "distance", distance,
                    "weapon", weapon));
            plugin.cosmetics().playKillEffect(killer, victim.getLocation());
        } else {
            String template = plugin.cosmetics().deathMessage(victim);
            if (template == null) {
                template = plugin.messages().deathMessage();
            }
            deathNotice = Msg.mini(Msg.replace(template,
                    "victim", victim.getName()));
        }
        event.deathMessage(null);
        plugin.roomMessages().sendToChannel(victim, deathNotice);
        plugin.cosmetics().playDeathEffect(victim, victim.getLocation());
        plugin.privateRooms().handleRoundDeath(victim, killer);
        playing.remove(victim.getUniqueId());
        plugin.combat().clear(victim.getUniqueId());
        plugin.quivers().clear(victim.getUniqueId());
        plugin.combatTag().clear(victim.getUniqueId());
    }

    public void quit(Player player) {
        if (plugin.duels() != null) {
            plugin.duels().onQuit(player);
        }
        playing.remove(player.getUniqueId());
        queuedNextMap.remove(player.getUniqueId());
        NoCheatPlusCompat.setCombat(player, false);
        plugin.quivers().clear(player.getUniqueId());
        plugin.arrows().clearFor(player.getUniqueId());
        plugin.combat().clear(player.getUniqueId());
    }

    /** 地图切换完成后，把预约玩家送入新战场。 */
    public void startQueued() {
        startingQueued = true;
        try {
            for (UUID id : List.copyOf(queuedNextMap)) {
                queuedNextMap.remove(id);
                Player player = Bukkit.getPlayer(id);
                if (player != null && player.isOnline() && !isPlaying(player)) {
                    if (PlatformScheduler.isFolia()) {
                        PlatformScheduler.runEntity(plugin, player, () -> start(player));
                    } else {
                        start(player);
                    }
                }
            }
        } finally {
            startingQueued = false;
        }
    }

    private void broadcastPublic(String mini, String... placeholders) {
        plugin.roomMessages().broadcastPublic(mini, placeholders);
    }

    private void broadcastFor(Player context, String mini, String... placeholders) {
        plugin.roomMessages().broadcastFor(context, mini, placeholders);
    }

    private void announceLevelUp(Player player, int before, int after) {
        if (after <= before) {
            return;
        }
        Msg.info(player, plugin.settings().prefix(),
                "<gradient:#f6d365:#fda085><bold>等级提升</bold></gradient> <white>Lv.%before%</white> <dark_gray>→</dark_gray> <white>Lv.%after%</white>",
                "before", String.valueOf(before), "after", String.valueOf(after));
    }

    private void giveOrDrop(Player player, ItemStack stack) {
        Map<Integer, ItemStack> leftover = player.getInventory().addItem(stack);
        for (ItemStack rest : leftover.values()) {
            player.getWorld().dropItemNaturally(player.getLocation(), rest);
        }
    }
}

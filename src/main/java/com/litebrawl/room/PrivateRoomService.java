package com.litebrawl.room;

import com.litebrawl.LiteBrawlPlugin;
import com.litebrawl.compat.AuthMeCompat;
import com.litebrawl.compat.GrimCompat;
import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.data.Profile;
import com.litebrawl.map.LiteMap;
import com.litebrawl.team.TeamService;
import com.litebrawl.util.Msg;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * 付费私人房间。
 *
 * <p>购买时异步复制当前激活地图的世界目录，再创建独立世界并把队长/获准带入的在线队员
 * 送入其中。私人世界不参与公共地图轮换，空房或超时后自动卸载并删除临时目录。</p>
 */
public final class PrivateRoomService {

    public static final int MAX_MEMBERS = 16;
    private static final long JOIN_ATTEMPT_COOLDOWN_MS = 750L;

    public record Result(boolean success, String message, String roomId) {
        public static Result ok(String message, String roomId) {
            return new Result(true, message, roomId);
        }

        public static Result failed(String message) {
            return new Result(false, message, null);
        }
    }

    public static final class Room {
        private final String id;
        private final UUID owner;
        private final String ownerName;
        private final String sourceMapId;
        private final String worldName;
        private volatile String joinCode = newJoinCode();
        private final Set<UUID> members = ConcurrentHashMap.newKeySet();
        private final Set<UUID> ready = ConcurrentHashMap.newKeySet();
        private final Set<UUID> spectators = ConcurrentHashMap.newKeySet();
        private final Set<UUID> roundAlive = ConcurrentHashMap.newKeySet();
        private final long createdAt = System.currentTimeMillis();
        private volatile long emptySince;
        private volatile boolean closing;
        private volatile boolean friendlyFire = true;
        private volatile boolean immediateRespawn = true;
        private volatile boolean fallDamage = true;
        private volatile boolean freeShop = true;
        private volatile boolean codeJoin = true;
        private volatile double pvpDamageMultiplier = 1.0D;
        private final boolean duelRoom;
        private volatile boolean casualDuel;
        private volatile boolean roundRunning;
        private volatile boolean roundStarting;
        private volatile boolean roundResetting;
        private volatile UUID lastWinner;
        private volatile UUID lastLoser;
        private final Map<UUID, List<ItemStack>> freeItems = new ConcurrentHashMap<>();
        private final Map<UUID, Integer> freeQuiverBonus = new ConcurrentHashMap<>();

        Room(String id, UUID owner, String ownerName, String sourceMapId, String worldName) {
            this(id, owner, ownerName, sourceMapId, worldName, false);
        }

        Room(String id, UUID owner, String ownerName, String sourceMapId, String worldName,
             boolean duelRoom) {
            this.id = id;
            this.owner = owner;
            this.ownerName = ownerName;
            this.sourceMapId = sourceMapId;
            this.worldName = worldName;
            this.duelRoom = duelRoom;
        }

        public String id() {
            return id;
        }

        public UUID owner() {
            return owner;
        }

        public String ownerName() {
            return ownerName;
        }

        public String sourceMapId() {
            return sourceMapId;
        }

        public String worldName() {
            return worldName;
        }

        public String joinCode() {
            return joinCode;
        }

        public synchronized String regenerateJoinCode() {
            joinCode = newJoinCode();
            return joinCode;
        }

        public Set<UUID> members() {
            return Set.copyOf(members);
        }

        public Set<UUID> readyMembers() {
            return Set.copyOf(ready);
        }

        public Set<UUID> spectators() {
            return Set.copyOf(spectators);
        }

        public boolean isReady(UUID playerId) {
            return playerId != null && ready.contains(playerId);
        }

        public synchronized boolean toggleReady(UUID playerId) {
            if (playerId == null || !members.contains(playerId)
                    || closing || roundRunning || roundStarting || roundResetting) {
                return false;
            }
            if (!ready.remove(playerId)) {
                ready.add(playerId);
                return true;
            }
            return false;
        }

        public boolean duelRoom() {
            return duelRoom;
        }

        public boolean casualDuel() {
            return casualDuel;
        }

        public boolean roundRunning() {
            return roundRunning;
        }

        public boolean roundStarting() {
            return roundStarting;
        }

        public boolean roundResetting() {
            return roundResetting;
        }

        public int aliveCount() {
            return roundAlive.size();
        }

        public boolean isRoundAlive(UUID playerId) {
            return playerId != null && roundAlive.contains(playerId);
        }

        public UUID lastWinner() {
            return lastWinner;
        }

        public UUID lastLoser() {
            return lastLoser;
        }

        public long createdAt() {
            return createdAt;
        }

        public boolean closing() {
            return closing;
        }

        public boolean friendlyFire() {
            return friendlyFire;
        }

        public void setFriendlyFire(boolean enabled) {
            this.friendlyFire = enabled;
        }

        public boolean immediateRespawn() {
            return immediateRespawn;
        }

        public void setImmediateRespawn(boolean enabled) {
            this.immediateRespawn = enabled;
        }

        public boolean fallDamage() {
            return fallDamage;
        }

        public void setFallDamage(boolean enabled) {
            this.fallDamage = enabled;
        }

        public boolean freeShop() {
            return freeShop;
        }

        public void setFreeShop(boolean enabled) {
            this.freeShop = enabled;
        }

        public boolean codeJoin() {
            return codeJoin;
        }

        public void setCodeJoin(boolean enabled) {
            this.codeJoin = enabled;
        }

        public double pvpDamageMultiplier() {
            return pvpDamageMultiplier;
        }

        public void setPvpDamageMultiplier(double multiplier) {
            this.pvpDamageMultiplier = Math.max(0.1D, Math.min(5.0D, multiplier));
        }

        public synchronized boolean addFreeItem(UUID playerId, ItemStack item) {
            List<ItemStack> items = freeItems.computeIfAbsent(
                    playerId, ignored -> new ArrayList<>());
            if (items.size() >= 64) {
                return false;
            }
            items.add(item.clone());
            return true;
        }

        public synchronized List<ItemStack> drainFreeItems(UUID playerId) {
            List<ItemStack> items = freeItems.remove(playerId);
            if (items == null || items.isEmpty()) {
                return List.of();
            }
            return items.stream().map(ItemStack::clone).toList();
        }

        public synchronized int freeQuiverBonus(UUID playerId) {
            return freeQuiverBonus.getOrDefault(playerId, 0);
        }

        public synchronized void setFreeQuiverBonus(UUID playerId, int bonus) {
            freeQuiverBonus.put(playerId, Math.max(0, bonus));
        }

        public synchronized int upgradeFreeQuiver(UUID playerId, int personalBonus,
                                                  int base, int max) {
            int bonus = freeQuiverBonus.getOrDefault(playerId, 0);
            int current = base + personalBonus + bonus;
            if (current >= max) {
                return -1;
            }
            freeQuiverBonus.put(playerId, bonus + 1);
            return current + 1;
        }

        public synchronized void clearPlayer(UUID playerId) {
            freeItems.remove(playerId);
            freeQuiverBonus.remove(playerId);
            ready.remove(playerId);
            spectators.remove(playerId);
            roundAlive.remove(playerId);
        }
    }

    private final LiteBrawlPlugin plugin;
    private final Map<String, Room> rooms = new ConcurrentHashMap<>();
    private final Map<UUID, String> roomByPlayer = new ConcurrentHashMap<>();
    private final Map<UUID, String> duelWatchers = new ConcurrentHashMap<>();
    private final AtomicBoolean copying = new AtomicBoolean();
    private final AtomicInteger sequence = new AtomicInteger();
    private final Map<UUID, Long> joinNextAttempt = new ConcurrentHashMap<>();
    private PlatformScheduler.Handle cleanupTask;
    private volatile boolean stopping;

    public PrivateRoomService(LiteBrawlPlugin plugin) {
        this.plugin = plugin;
    }

    public void start() {
        stopping = false;
        cleanupStaleWorlds();
        cleanupTask = PlatformScheduler.runTimer(plugin, 100L, 100L, this::tick);
    }

    public void stop() {
        stopping = true;
        if (cleanupTask != null) {
            cleanupTask.cancel();
            cleanupTask = null;
        }
        for (Room room : new ArrayList<>(rooms.values())) {
            unloadAndDelete(room, true);
        }
        rooms.clear();
        roomByPlayer.clear();
        duelWatchers.clear();
        joinNextAttempt.clear();
        copying.set(false);
    }

    public Room roomOf(UUID playerId) {
        String roomId = playerId == null ? null : roomByPlayer.get(playerId);
        return roomId == null ? null : rooms.get(roomId);
    }

    public Collection<Room> rooms() {
        return List.copyOf(rooms.values());
    }

    public boolean isCopying() {
        return copying.get();
    }

    public boolean isInRoom(Player player) {
        return roomOf(player == null ? null : player.getUniqueId()) != null;
    }

    public boolean isWatchingDuel(Player player) {
        return player != null && duelWatchers.containsKey(player.getUniqueId());
    }

    public List<Room> activeDuels() {
        return rooms.values().stream()
                .filter(room -> room.duelRoom() && room.roundRunning()
                        && !room.closing())
                .sorted(java.util.Comparator.comparing(Room::id))
                .toList();
    }

    /** 让大厅玩家进入一个正在进行的约战观战。 */
    public boolean watchDuel(Player viewer, Room room) {
        if (viewer == null || room == null || room.closing()
                || !room.duelRoom() || !room.roundRunning()
                || roomByPlayer.containsKey(viewer.getUniqueId())
                || duelWatchers.containsKey(viewer.getUniqueId())
                || plugin.game().isPlaying(viewer) || plugin.game().isStarting(viewer)
                || plugin.duels().isPreparing(viewer)) {
            return false;
        }
        Player target = room.roundAlive.stream()
                .map(Bukkit::getPlayer)
                .filter(player -> player != null && player.isOnline())
                .findFirst().orElse(null);
        if (target == null) {
            return false;
        }
        duelWatchers.put(viewer.getUniqueId(), room.id());
        PlatformScheduler.runEntity(plugin, viewer, () -> {
            if (!viewer.isOnline() || room.closing()) {
                duelWatchers.remove(viewer.getUniqueId(), room.id());
                return;
            }
            plugin.game().quit(viewer);
            clearSpectatorTarget(viewer);
            viewer.setGameMode(org.bukkit.GameMode.SPECTATOR);
            GrimCompat.teleport(plugin, viewer, target.getLocation(), null);
            PlatformScheduler.runEntityLater(plugin, viewer, 2L, () -> {
                if (viewer.isOnline() && target.isOnline()
                        && viewer.getGameMode() == org.bukkit.GameMode.SPECTATOR
                        && isWatchingDuel(viewer)) {
                    viewer.teleportAsync(target.getLocation()).thenRun(() ->
                            PlatformScheduler.runEntity(plugin, viewer, () -> {
                                if (viewer.isOnline() && target.isOnline()
                                        && viewer.getGameMode()
                                        == org.bukkit.GameMode.SPECTATOR
                                        && isWatchingDuel(viewer)) {
                                    viewer.setSpectatorTarget(target);
                                }
                            }));
                }
            });
            Msg.info(viewer, plugin.settings().prefix(),
                    "<gray>正在观战约战。</gray> <dark_gray>·</dark_gray> "
                            + "<gray>输入 </gray><white>/spawn</white><gray> 返回大厅</gray>");
        });
        return true;
    }

    public boolean stopWatchingDuel(Player viewer) {
        if (viewer == null) {
            return false;
        }
        String removed = duelWatchers.remove(viewer.getUniqueId());
        if (removed == null) {
            return false;
        }
        PlatformScheduler.runEntity(plugin, viewer, () -> {
            clearSpectatorTarget(viewer);
            plugin.game().prepareLobby(viewer);
        });
        return true;
    }

    public boolean allowsFriendlyFire(Player victim, Player attacker) {
        if (victim == null || attacker == null) {
            return false;
        }
        Room room = roomOf(victim.getUniqueId());
        return room != null && room.friendlyFire()
                && room.members.contains(attacker.getUniqueId());
    }

    public boolean immediateRespawnFor(Player player) {
        Room room = roomOf(player == null ? null : player.getUniqueId());
        return room == null ? plugin.settings().immediateRespawn() : room.immediateRespawn();
    }

    public boolean fallDamageFor(Player player) {
        Room room = roomOf(player == null ? null : player.getUniqueId());
        return room == null ? plugin.settings().fallDamage() : room.fallDamage();
    }

    public boolean freeShopFor(Player player) {
        Room room = roomOf(player == null ? null : player.getUniqueId());
        return room != null && room.freeShop();
    }

    public double damageMultiplierFor(Player victim) {
        Room room = roomOf(victim == null ? null : victim.getUniqueId());
        return room == null ? 1.0D : room.pvpDamageMultiplier();
    }

    public int freeQuiverBonusFor(Player player) {
        Room room = roomOf(player == null ? null : player.getUniqueId());
        return room == null ? 0 : room.freeQuiverBonus(player.getUniqueId());
    }

    public boolean addFreeItem(Player player, ItemStack item) {
        Room room = roomOf(player == null ? null : player.getUniqueId());
        return room != null && item != null && room.addFreeItem(player.getUniqueId(), item);
    }

    public List<ItemStack> drainFreeItems(Player player) {
        Room room = roomOf(player == null ? null : player.getUniqueId());
        return room == null ? List.of() : room.drainFreeItems(player.getUniqueId());
    }

    public int upgradeFreeQuiver(Player player) {
        Room room = roomOf(player == null ? null : player.getUniqueId());
        if (room == null) {
            return -1;
        }
        UUID id = player.getUniqueId();
        int base = plugin.settings().kitArrows();
        int max = base + plugin.settings().quiverMaxBonus();
        return room.upgradeFreeQuiver(
                id, plugin.profiles().get(player).quiverBonus(), base, max);
    }

    /** 私人房间内死亡后的重生点；不在房间则返回 null。 */
    public Location respawnLocation(Player player) {
        return lobbyLocation(player);
    }

    /** 私人房间大厅：克隆世界内的原地图大厅出生点。 */
    public Location lobbyLocation(Player player) {
        Room room = roomOf(player == null ? null : player.getUniqueId());
        if (room == null || room.closing()) {
            return null;
        }
        World world = Bukkit.getWorld(room.worldName);
        if (world == null) {
            return null;
        }
        LiteMap source = plugin.maps().byId(room.sourceMapId).orElse(null);
        Location spawn = source == null ? null : source.spawn();
        if (spawn == null) {
            return world.getSpawnLocation();
        }
        return new Location(world, spawn.getX(), spawn.getY(), spawn.getZ(),
                spawn.getYaw(), spawn.getPitch());
    }

    /** 私人房间战场随机出生点。 */
    public Location arenaSpawn(Player player) {
        Room room = roomOf(player == null ? null : player.getUniqueId());
        if (room == null || room.closing()) {
            return null;
        }
        World world = Bukkit.getWorld(room.worldName);
        if (world == null) {
            return null;
        }
        LiteMap source = plugin.maps().byId(room.sourceMapId).orElse(null);
        Location target = source == null ? null : plugin.maps().randomSpawn(source, world);
        return target == null ? world.getSpawnLocation() : target;
    }

    public void onPlayerLeft(Player player) {
        if (player == null) {
            return;
        }
        UUID playerId = player.getUniqueId();
        String roomId = roomByPlayer.remove(playerId);
        Room room = roomId == null ? null : rooms.get(roomId);
        if (room == null) {
            return;
        }
        if (room.roundRunning() && room.roundAlive.remove(playerId)) {
            if (room.duelRoom() || room.roundAlive.size() <= 1) {
                UUID winner = room.roundAlive.stream().findFirst().orElse(null);
                finishRound(room, winner, playerId, "离开房间");
            }
        }
        boolean ownerLeaving = room.owner.equals(playerId);
        room.members.remove(playerId);
        room.clearPlayer(playerId);
        if (room.members.isEmpty()) {
            room.emptySince = System.currentTimeMillis();
        }
        // 房主是房间的唯一管理者；房主退出或掉线时不能让队员留在失去管理的世界里。
        if (ownerLeaving && !room.closing) {
            close(room, "房主已离开");
        }
    }

    public void onQuit(Player player) {
        if (player != null) {
            joinNextAttempt.remove(player.getUniqueId());
            duelWatchers.remove(player.getUniqueId());
        }
        onPlayerLeft(player);
    }

    public void create(Player leader, Consumer<Result> callback) {
        createInternal(leader, null, false, false, callback);
    }

    /** 约战由系统创建隔离房间，不消耗私人房间解锁费，也不要求创建权限。 */
    public void createDuel(Player first, Player second, Consumer<Result> callback) {
        if (first == null || second == null
                || first.getUniqueId().equals(second.getUniqueId())) {
            deliver(first, callback, Result.failed("约战双方必须是在线玩家"));
            return;
        }
        createInternal(first, List.of(first.getUniqueId(), second.getUniqueId()),
                true, true, callback);
    }

    private void createInternal(Player leader, List<UUID> forcedParticipants,
                                boolean freeDuel, boolean duelRoom,
                                Consumer<Result> callback) {
        if (leader == null) {
            deliver(leader, callback, Result.failed("只有玩家可以创建私人房间"));
            return;
        }
        if (!AuthMeCompat.isAuthenticated(leader)) {
            deliver(leader, callback, Result.failed("请先完成 AuthMe 登录"));
            return;
        }
        if (plugin.game().isPlaying(leader) || plugin.game().isStarting(leader)
                || isWatchingDuel(leader) || (!freeDuel && plugin.duels().isPreparing(leader))) {
            deliver(leader, callback, Result.failed("请先回到公共大厅再创建房间"));
            return;
        }
        if (!freeDuel && !plugin.settings().privateRoomEnabled()) {
            deliver(leader, callback, Result.failed("私人房间功能已被服主关闭"));
            return;
        }
        if (!freeDuel && !leader.hasPermission("litebrawl.private-room.create")) {
            deliver(leader, callback, Result.failed("你没有创建私人房间的权限"));
            return;
        }
        TeamService.Team team = plugin.teams().teamOf(leader.getUniqueId());
        if (!freeDuel && team != null && !team.leader().equals(leader.getUniqueId())) {
            deliver(leader, callback, Result.failed("只有队长可以创建私人房间"));
            return;
        }
        if (roomOf(leader.getUniqueId()) != null) {
            deliver(leader, callback, Result.failed("你已经在私人房间里"));
            return;
        }
        if (forcedParticipants != null) {
            for (UUID participantId : forcedParticipants) {
                if (participantId.equals(leader.getUniqueId())) {
                    continue;
                }
                Player participant = Bukkit.getPlayer(participantId);
                if (participant == null || !participant.isOnline()
                        || !AuthMeCompat.isAuthenticated(participant)
                        || roomOf(participantId) != null
                        || plugin.game().isPlaying(participant)) {
                    deliver(leader, callback,
                            Result.failed("另一名约战玩家已离线或进入其他游戏"));
                    return;
                }
            }
        }
        if (!copying.compareAndSet(false, true)) {
            deliver(leader, callback, Result.failed("另一个私人房间正在创建，请稍后再试"));
            return;
        }

        LiteMap sourceMap = plugin.maps().active().orElse(null);
        if (sourceMap == null || sourceMap.world() == null) {
            copying.set(false);
            deliver(leader, callback, Result.failed("当前没有可克隆的激活地图"));
            return;
        }
        if (sourceMap.spawnPoints().isEmpty()) {
            copying.set(false);
            deliver(leader, callback, Result.failed(
                    "当前地图还没有扫描出生方块，请管理员先执行 /map scan"));
            return;
        }
        Profile profile = plugin.profiles().get(leader);
        if (!plugin.profiles().isAvailable(leader.getUniqueId())) {
            copying.set(false);
            deliver(leader, callback, Result.failed("玩家数据尚未加载"));
            return;
        }
        boolean unlocked = freeDuel || profile.privateRoomUnlocked();
        long cost = unlocked ? 0L : plugin.settings().privateRoomCost();
        if (!unlocked && profile.getCoins() < cost) {
            copying.set(false);
            deliver(leader, callback, Result.failed(
                    "尚未解锁私人房间，首次需要 " + cost + " 硬币"));
            return;
        }

        Set<UUID> participants = new LinkedHashSet<>();
        if (forcedParticipants != null) {
            participants.addAll(forcedParticipants);
        } else {
            participants.add(leader.getUniqueId());
        }
        if (forcedParticipants == null && team != null
                && leader.hasPermission("litebrawl.private-room.team")) {
            for (UUID memberId : team.members()) {
                if (participants.size() >= MAX_MEMBERS) {
                    break;
                }
                Player member = Bukkit.getPlayer(memberId);
                if (member != null && member.isOnline() && roomOf(memberId) == null
                        && !plugin.game().isPlaying(member)
                        && AuthMeCompat.isAuthenticated(member)) {
                    participants.add(memberId);
                }
            }
        }

        String worldName = nextWorldName(leader);
        File container = Bukkit.getWorldContainer();
        Path source = sourceMap.world().getWorldFolder().toPath();
        Path target = container.toPath().resolve(worldName).normalize();
        World sourceWorld = sourceMap.world();
        boolean previousAutoSave = sourceWorld.isAutoSave();
        long maxBytes = plugin.settings().privateRoomMaxCopyMegabytes() * 1024L * 1024L;
        try {
            sourceWorld.setAutoSave(false);
            sourceWorld.save();
            PlatformScheduler.runAsync(plugin, () -> {
                try {
                    copyWorld(source, target, maxBytes);
                    PlatformScheduler.run(plugin, () -> finishCreate(
                            leader, sourceMap, worldName, participants,
                            cost, freeDuel, duelRoom, callback));
                } catch (IOException | RuntimeException ex) {
                    try {
                        deleteDirectory(target, container.toPath());
                    } catch (IOException ignored) {
                    }
                    copying.set(false);
                    deliver(leader, callback, Result.failed("克隆地图失败: " + ex.getMessage()));
                } finally {
                    try {
                        PlatformScheduler.run(plugin, () -> {
                            if (sourceMap.world() == sourceWorld) {
                                sourceWorld.setAutoSave(previousAutoSave);
                            }
                        });
                    } catch (RuntimeException ignored) {
                        // 服务器已停止调度。
                    }
                }
            });
        } catch (RuntimeException ex) {
            copying.set(false);
            sourceWorld.setAutoSave(previousAutoSave);
            deliver(leader, callback, Result.failed("无法启动地图克隆: " + ex.getMessage()));
        }
    }

    private void finishCreate(Player leader, LiteMap sourceMap, String worldName,
                              Set<UUID> participants, long cost,
                              boolean freeDuel, boolean duelRoom,
                              Consumer<Result> callback) {
        if (stopping || !plugin.isEnabled()) {
            cleanupCopiedWorld(worldName, true);
            copying.set(false);
            return;
        }
        if (!leader.isOnline() || sourceMap == null || sourceMap.world() == null
                || !plugin.profiles().isAvailable(leader.getUniqueId())) {
            cleanupCopiedWorld(worldName, false);
            copying.set(false);
            deliver(leader, callback, Result.failed("房主已离线或地图已卸载"));
            return;
        }
        if (duelRoom && participants.stream().anyMatch(id -> {
            Player member = Bukkit.getPlayer(id);
            return member == null || !member.isOnline() || roomOf(id) != null
                    || isWatchingDuel(member) || plugin.game().isPlaying(member)
                    || !plugin.profiles().isAvailable(id) || !AuthMeCompat.isAuthenticated(member);
        })) {
            cleanupCopiedWorld(worldName, false);
            copying.set(false);
            deliver(leader, callback, Result.failed("有玩家已离线或进入其他游戏"));
            return;
        }
        World world;
        try {
            world = Bukkit.createWorld(WorldCreator.name(worldName));
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("载入克隆世界失败：" + ex.getMessage());
            world = null;
        }
        if (world == null) {
            copying.set(false);
            if (Bukkit.getWorld(worldName) == null) {
                cleanupCopiedWorld(worldName, false);
            }
            deliver(leader, callback, Result.failed("加载克隆世界失败"));
            return;
        }
        world.setDifficulty(org.bukkit.Difficulty.EASY);
        Profile profile = plugin.profiles().get(leader);
        boolean alreadyUnlocked = profile.privateRoomUnlocked();
        boolean charged = freeDuel;
        if (!freeDuel && leader.isOnline()
                && plugin.profiles().isAvailable(leader.getUniqueId())) {
            if (alreadyUnlocked) {
                charged = true;
            } else if (profile.getCoins() >= cost) {
                charged = profile.spendCoinsAtomically(cost,
                        () -> profile.setPrivateRoomUnlocked(true));
            }
        }
        boolean newlyUnlocked = !freeDuel && charged && !alreadyUnlocked;
        if (!charged) {
            Bukkit.unloadWorld(world, false);
            cleanupCopiedWorld(worldName, false);
            copying.set(false);
            deliver(leader, callback, Result.failed(
                    "首次解锁需要 " + cost + " 硬币，或玩家数据尚未加载"));
            return;
        }
        if (newlyUnlocked) {
            plugin.profiles().saveAsync(profile);
        }

        plugin.maps().registerRuntimeWorld(world);
        plugin.worldBorderPearls().apply(world);
        String roomId = worldName;
        Room room = new Room(roomId, leader.getUniqueId(), leader.getName(),
                sourceMap.id(), worldName, duelRoom);
        room.setFreeShop(plugin.settings().privateRoomFreeShop());
        room.setImmediateRespawn(plugin.settings().immediateRespawn());
        room.setFallDamage(plugin.settings().fallDamage());
        rooms.put(roomId, room);
        plugin.callApiEvent(new com.litebrawl.api.event.LiteBrawlRoomCreateEvent(
                plugin, roomId, leader.getName(), duelRoom));
        if (!duelRoom) {
            plugin.bots().spawnRoomBots(worldName, sourceMap);
        }
        for (UUID id : participants) {
            Player player = Bukkit.getPlayer(id);
            if (player == null || !player.isOnline()) {
                continue;
            }
            plugin.duels().leaveQueue(player);
            plugin.game().cancelNextMap(player);
            room.members.add(id);
            roomByPlayer.put(id, roomId);
            PlatformScheduler.runEntity(plugin, player, () -> {
                if (player.isOnline() && !room.closing && roomOf(id) == room) {
                    plugin.game().enterPrivateLobby(player);
                }
            });
        }
        // 约战由 DuelService 在双方精力处理成功后启动，避免先开局再扣费。
        copying.set(false);
        deliver(leader, callback, Result.ok("私人房间已创建：" + worldName
                + (newlyUnlocked ? "；已永久解锁，以后创建免费" : ""), roomId));
    }

    private void cleanupStaleWorlds() {
        String prefix = plugin.settings().privateRoomWorldPrefix();
        if (prefix == null || prefix.isBlank()) {
            return;
        }
        Pattern generated = Pattern.compile(
                Pattern.quote(prefix) + "[0-9a-f]{8}_[0-9a-z]+_[0-9a-z]+");
        File container = Bukkit.getWorldContainer();
        File[] children = container.listFiles();
        if (children == null) {
            return;
        }
        Path root = container.toPath().toAbsolutePath().normalize();
        for (File child : children) {
            if (!child.isDirectory() || Files.isSymbolicLink(child.toPath())
                    || Bukkit.getWorld(child.getName()) != null
                    || plugin.maps().all().stream()
                    .anyMatch(map -> map.worldName().equals(child.getName()))
                    || !generated.matcher(child.getName()).matches()) {
                continue;
            }
            Path target = child.toPath().toAbsolutePath().normalize();
            try {
                PlatformScheduler.runAsync(plugin, () -> {
                    try {
                        deleteDirectory(target, root);
                    } catch (IOException ex) {
                        plugin.getLogger().warning("清理遗留私人房间失败 " + target
                                + ": " + ex.getMessage());
                    }
                });
            } catch (RuntimeException ex) {
                plugin.getLogger().warning("无法调度遗留私人房间清理: " + ex.getMessage());
            }
        }
    }

    public boolean leave(Player player) {
        Room room = roomOf(player.getUniqueId());
        if (room == null) {
            return false;
        }
        onPlayerLeft(player);
        plugin.game().prepareLobby(player);
        Msg.info(player, plugin.settings().prefix(), "<gray>已离开私人房间。</gray>");
        return true;
    }

    /** 通过房主分享的 6 位邀请码加入私人房间。 */
    public Result join(Player player, String rawCode) {
        if (player == null) {
            return Result.failed("只有玩家可以加入私人房间");
        }
        if (!AuthMeCompat.isAuthenticated(player)) {
            return Result.failed("请先完成 AuthMe 登录");
        }
        if (!plugin.settings().privateRoomEnabled()) {
            return Result.failed("私人房间功能已被服主关闭");
        }
        if (roomOf(player.getUniqueId()) != null) {
            return Result.failed("你已经在私人房间里");
        }
        String code = rawCode == null ? "" : rawCode.trim().toUpperCase(Locale.ROOT);
        if (code.isEmpty()) {
            return Result.failed("请输入私人房间邀请码");
        }
        long now = System.currentTimeMillis();
        Long next = joinNextAttempt.get(player.getUniqueId());
        if (next != null && now < next) {
            return Result.failed("尝试太频繁，请稍后再试");
        }
        joinNextAttempt.put(player.getUniqueId(), now + JOIN_ATTEMPT_COOLDOWN_MS);
        Room room = rooms.values().stream()
                .filter(candidate -> !candidate.closing && !candidate.duelRoom()
                        && candidate.joinCode.equalsIgnoreCase(code))
                .findFirst().orElse(null);
        if (room == null) {
            return Result.failed("邀请码无效或房间已关闭");
        }
        if (!room.codeJoin) {
            return Result.failed("房主已关闭邀请码加入");
        }
        if (room.members.size() >= MAX_MEMBERS) {
            return Result.failed("房间已满员（最多 " + MAX_MEMBERS + " 人）");
        }
        if (plugin.game().isPlaying(player) || plugin.game().isStarting(player)
                || plugin.duels().isPreparing(player) || isWatchingDuel(player)) {
            return Result.failed("请先回到公共大厅再加入私人房间");
        }
        if (!plugin.profiles().isAvailable(player.getUniqueId())) {
            return Result.failed("玩家数据尚未加载完成");
        }
        plugin.duels().leaveQueue(player);
        plugin.game().cancelNextMap(player);
        room.members.add(player.getUniqueId());
        roomByPlayer.put(player.getUniqueId(), room.id());
        PlatformScheduler.runEntity(plugin, player, () -> {
            if (player.isOnline() && !room.closing) {
                plugin.game().enterPrivateLobby(player);
            }
        });
        List<Player> onlineMembers = new ArrayList<>();
        for (UUID memberId : room.members) {
            Player member = Bukkit.getPlayer(memberId);
            if (member != null && member.isOnline()) {
                onlineMembers.add(member);
            }
        }
        PlatformScheduler.forEachPlayer(plugin, onlineMembers,
                viewer -> Msg.info(viewer, plugin.settings().prefix(),
                        "<green>%player% 通过邀请码加入了私人房间。</green>",
                        "player", player.getName()));
        return Result.ok("已通过邀请码加入私人房间：" + room.id(), room.id());
    }

    /**
     * 把当前队伍里尚未进入房间的在线队员拉进房间。
     *
     * @return 新增人数；非房主、非队长或房间不可用时返回 -1
     */
    public int syncTeam(Player leader) {
        if (leader == null || !AuthMeCompat.isAuthenticated(leader)) {
            return -1;
        }
        Room room = roomOf(leader == null ? null : leader.getUniqueId());
        if (room == null || room.closing() || room.duelRoom()
                || !room.owner.equals(leader.getUniqueId())) {
            return -1;
        }
        TeamService.Team team = plugin.teams().teamOf(leader.getUniqueId());
        if (team == null || !team.leader().equals(leader.getUniqueId())) {
            return -1;
        }
        World world = Bukkit.getWorld(room.worldName);
        LiteMap source = plugin.maps().byId(room.sourceMapId).orElse(null);
        if (world == null || source == null) {
            return -1;
        }
        int added = 0;
        for (UUID memberId : team.members()) {
            if (room.members.size() >= MAX_MEMBERS) {
                break;
            }
            if (room.members.contains(memberId) || roomOf(memberId) != null) {
                continue;
            }
            Player member = Bukkit.getPlayer(memberId);
            if (member == null || !member.isOnline()
                    || plugin.game().isPlaying(member)
                    || !AuthMeCompat.isAuthenticated(member)
                    || !plugin.profiles().isAvailable(memberId)) {
                continue;
            }
            room.members.add(memberId);
            roomByPlayer.put(memberId, room.id());
            PlatformScheduler.runEntity(plugin, member, () -> {
                if (member.isOnline() && !room.closing) {
                    plugin.game().enterPrivateLobby(member);
                }
            });
            added++;
        }
        return added;
    }

    /** 房主/管理员把指定成员移出房间。 */
    public boolean kick(Room room, UUID targetId) {
        if (room == null || room.closing() || room.duelRoom() || targetId == null
                || room.owner.equals(targetId) || !room.members.contains(targetId)) {
            return false;
        }
        Player target = Bukkit.getPlayer(targetId);
        if (target != null && target.isOnline() && plugin.combatTag().inCombat(target)) {
            return false;
        }
        room.members.remove(targetId);
        roomByPlayer.remove(targetId, room.id());
        room.clearPlayer(targetId);
        if (target != null && target.isOnline()) {
            PlatformScheduler.runEntity(plugin, target, () -> {
                plugin.game().prepareLobby(target);
                Msg.info(target, plugin.settings().prefix(),
                        "<red>你已被房主移出私人房间。</red>");
            });
        }
        return true;
    }

    /** 把房间内未处于战斗标签的成员统一送回房间大厅。 */
    public int sendAllToLobby(Room room) {
        if (room == null || room.closing()) {
            return 0;
        }
        if (room.roundRunning()) {
            if (room.duelRoom()) {
                return 0;
            }
            int total = room.members().size();
            finishRound(room, null, null, "房主重置回合");
            return total;
        }
        int moved = 0;
        for (UUID id : room.members()) {
            Player player = Bukkit.getPlayer(id);
            if (player == null || !player.isOnline()
                    || plugin.combatTag().inCombat(player)) {
                continue;
            }
            PlatformScheduler.runEntity(plugin, player,
                    () -> plugin.game().enterPrivateLobby(player));
            moved++;
        }
        return moved;
    }

    /** 回合中主动 /spawn：观战者直接退场；参赛者按弃权处理并触发自动结算。 */
    public boolean leaveRound(Player player) {
        Room room = player == null ? null : roomOf(player.getUniqueId());
        if (room == null || !room.roundRunning()) {
            return false;
        }
        UUID id = player.getUniqueId();
        if (room.spectators.remove(id)) {
            return true;
        }
        if (!room.roundAlive.remove(id)) {
            return true;
        }
        if (room.duelRoom() || room.roundAlive.size() <= 1) {
            UUID winner = room.roundAlive.stream().findFirst().orElse(null);
            finishRound(room, winner, id, "退出回合");
        }
        return true;
    }

    /** 切换准备状态；准备者成为下一回合参赛者，未准备者作为观战者。 */
    public boolean toggleReady(Player player) {
        if (player == null) {
            return false;
        }
        Room room = roomOf(player.getUniqueId());
        if (room == null || room.closing() || room.duelRoom() || room.roundRunning()
                || room.roundResetting()
                || plugin.combatTag().inCombat(player)) {
            return false;
        }
        boolean ready = room.toggleReady(player.getUniqueId());
        plugin.roomMessages().broadcastRoom(room, ready
                        ? "<green>%player% 已准备就绪。</green>"
                        : "<gray>%player% 取消准备，将作为观战者。</gray>",
                "player", player.getName());
        return true;
    }

    /** 房主开始普通房间回合，约战必须由双方接受后通过约战服务启动。 */
    public Result startRound(Room room, Player actor) {
        if (room == null || actor == null || room.closing()) {
            return Result.failed("房间不可用");
        }
        if (!room.owner().equals(actor.getUniqueId())
                && !actor.hasPermission("litebrawl.private-room.admin")) {
            return Result.failed("只有房主可以开始回合");
        }
        if (room.roundRunning() || room.roundStarting() || room.roundResetting()) {
            return Result.failed("当前回合正在进行中");
        }
        if (room.duelRoom()) {
            return Result.failed("请使用 /duel rematch 邀请对手重赛");
        }
        if (room.readyMembers().isEmpty()) {
            return Result.failed("至少需要一名已准备玩家");
        }
        if (!startRoundInternal(room, actor)) {
            return Result.failed("回合启动失败，请稍后重试");
        }
        return Result.ok("回合已开始", room.id());
    }

    /** 双方接受重赛后，在现有约战房间直接准备并开下一回合。 */
    public Result startDuelRematch(Room room, Player actor) {
        return startDuelRound(room, actor, room != null && room.casualDuel());
    }

    public Result startDuelRound(Room room, Player actor, boolean casual) {
        if (room == null || actor == null || room.closing() || !room.duelRoom()) {
            return Result.failed("约战房间已失效");
        }
        if (!room.members().contains(actor.getUniqueId())
                || room.members().size() != 2) {
            return Result.failed("约战双方不再处于同一房间");
        }
        if (room.roundRunning() || room.roundStarting() || room.roundResetting()) {
            return Result.failed("当前回合尚未结束");
        }
        for (UUID id : room.members()) {
            Player member = Bukkit.getPlayer(id);
            if (member == null || !member.isOnline() || !plugin.profiles().isAvailable(id)
                    || roomOf(id) != room || !AuthMeCompat.isAuthenticated(member)) {
                return Result.failed("约战玩家已离线或离开房间");
            }
        }
        room.casualDuel = casual;
        for (UUID id : room.members()) {
            if (!room.isReady(id)) {
                room.toggleReady(id);
            }
        }
        return startRoundInternal(room, actor)
                ? Result.ok("重赛已开始", room.id()) : Result.failed("无法开始重赛");
    }

    private static void clearSpectatorTarget(Player player) {
        if (player.getGameMode() == org.bukkit.GameMode.SPECTATOR) {
            player.setSpectatorTarget(null);
        }
    }

    private boolean startRoundInternal(Room room, Player actor) {
        if (room == null || room.closing()) {
            return false;
        }
        World world = Bukkit.getWorld(room.worldName);
        LiteMap source = plugin.maps().byId(room.sourceMapId).orElse(null);
        if (world == null || source == null) {
            return false;
        }
        List<Location> positions = com.litebrawl.map.BattleSpawns.roomPositions(source, world,
                plugin.settings().spawnYOffset());
        if (positions.isEmpty()) {
            return false;
        }
        Set<UUID> participants;
        synchronized (room) {
            if (room.roundRunning() || room.roundStarting() || room.roundResetting()) {
                return false;
            }
            participants = new LinkedHashSet<>(room.readyMembers());
            if (participants.isEmpty()
                    || (room.duelRoom() && participants.size() != 2)) {
                return false;
            }
            room.roundStarting = true;
            room.roundAlive.clear();
            room.roundAlive.addAll(participants);
            room.spectators.clear();
            for (UUID memberId : room.members) {
                if (!participants.contains(memberId)) {
                    room.spectators.add(memberId);
                }
            }
        }
        room.roundRunning = true;
        room.roundStarting = false;
        int started = 0;
        for (UUID memberId : participants) {
            Player member = Bukkit.getPlayer(memberId);
            if (member == null || !member.isOnline()) {
                continue;
            }
            Location target = positions.get(started++ % positions.size()).clone();
            PlatformScheduler.runEntity(plugin, member, () -> {
                if (!room.closing() && room.roundRunning() && roomOf(memberId) == room
                        && room.roundAlive.contains(memberId) && member.isOnline()) {
                    plugin.game().startPrivateRoom(member, target);
                }
            });
        }
        for (UUID spectatorId : room.spectators()) {
            Player spectator = Bukkit.getPlayer(spectatorId);
            if (spectator != null && spectator.isOnline()) {
                PlatformScheduler.runEntity(plugin, spectator,
                        () -> enterRoundSpectator(spectator));
            }
        }
        plugin.roomMessages().broadcastRoom(room,
                started >= 2
                        ? "<gold>回合开始！</gold> <gray>参赛 <white>%players%</white> 人 · 观战 <white>%spectators%</white> 人</gray>"
                        : "<gold>单人练习回合开始。</gold>",
                "players", String.valueOf(started),
                "spectators", String.valueOf(room.spectators().size()));
        return true;
    }

    public boolean isRoundSpectator(Player player) {
        Room room = player == null ? null : roomOf(player.getUniqueId());
        return room != null && room.roundRunning()
                && room.spectators.contains(player.getUniqueId());
    }

    /** 把观战者切入旁观模式并锁定一名存活参赛者。 */
    public void enterRoundSpectator(Player player) {
        Room room = roomOf(player == null ? null : player.getUniqueId());
        if (room == null || room.closing()) {
            return;
        }
        plugin.game().quit(player);
        clearSpectatorTarget(player);
        player.setGameMode(org.bukkit.GameMode.SPECTATOR);
        Location target = arenaSpawn(player);
        if (target != null) {
            GrimCompat.teleport(plugin, player, target, null);
        }
        Player alive = room.roundAlive.stream()
                .map(Bukkit::getPlayer)
                .filter(candidate -> candidate != null && candidate.isOnline()
                        && plugin.game().isPlaying(candidate))
                .findFirst().orElse(null);
        if (alive != null) {
            PlatformScheduler.runEntityLater(plugin, player, 2L, () -> {
                if (player.isOnline() && player.getGameMode()
                        == org.bukkit.GameMode.SPECTATOR
                        && isRoundSpectator(player)) {
                    player.teleportAsync(alive.getLocation()).thenRun(() ->
                            PlatformScheduler.runEntity(plugin, player, () -> {
                                if (player.isOnline() && alive.isOnline()
                                        && player.getGameMode()
                                        == org.bukkit.GameMode.SPECTATOR) {
                                    player.setSpectatorTarget(alive);
                                }
                            }));
                }
            });
        }
        Msg.info(player, plugin.settings().prefix(),
                "<gray>你正在观战本回合。</gray>");
    }

    /**
     * 处理回合内死亡。回合继续时把死者转为观战者；约战或只剩一人时结束回合。
     */
    public boolean handleRoundDeath(Player victim, Player killer) {
        Room room = roomOf(victim == null ? null : victim.getUniqueId());
        if (room == null || !room.roundRunning()
                || !room.roundAlive.remove(victim.getUniqueId())) {
            return false;
        }
        UUID killerId = killer != null && room.roundAlive.contains(killer.getUniqueId())
                ? killer.getUniqueId() : null;
        if (room.duelRoom() || room.roundAlive.size() <= 1) {
            UUID winner = killerId != null ? killerId
                    : room.roundAlive.stream().findFirst().orElse(null);
            PlatformScheduler.runLater(plugin, 2L,
                    () -> finishRound(room, winner, victim.getUniqueId(), "阵亡"));
            return false;
        }
        room.spectators.add(victim.getUniqueId());
        return true;
    }

    /** 战斗中断线：约战将胜利判给仍在场的对手，并自动重置本回合。 */
    public boolean handleDisconnect(Player victim) {
        Room room = roomOf(victim == null ? null : victim.getUniqueId());
        if (room == null || !room.roundRunning()
                || !room.roundAlive.remove(victim.getUniqueId())) {
            return false;
        }
        if (room.duelRoom() || room.roundAlive.size() <= 1) {
            UUID winner = room.roundAlive.stream().findFirst().orElse(null);
            finishRound(room, winner, victim.getUniqueId(), "掉线");
        }
        return true;
    }

    /** 回合结束后复位准备状态、结算约战 ELO，并异步恢复克隆世界区域。 */
    private void finishRound(Room room, UUID winnerId, UUID loserId, String reason) {
        if (room == null || room.closing()) {
            return;
        }
        synchronized (room) {
            if (!room.roundRunning) {
                return;
            }
            room.roundRunning = false;
            room.roundStarting = false;
            room.roundResetting = false;
            room.lastWinner = winnerId;
            room.lastLoser = loserId;
            room.roundAlive.clear();
            room.ready.clear();
            room.spectators.clear();
        }
        if (room.duelRoom()) {
            plugin.duels().onDuelFinished(room, winnerId, loserId, reason);
        } else {
            plugin.roomMessages().broadcastRoom(room,
                    "<gold>本回合结束。</gold> <gray>已自动复位，可重新准备下一回合。</gray>");
        }
        LiteMap source = plugin.maps().byId(room.sourceMapId).orElse(null);
        World world = Bukkit.getWorld(room.worldName);
        boolean willReset = source != null && world != null && source.regionResetEnabled()
                && plugin.regions().hasSnapshot(source.id());
        if (willReset) {
            room.roundResetting = true;
            plugin.regions().resetWorldAsync(source, world, result -> {
                room.roundResetting = false;
                if (!result.success()) {
                    plugin.getLogger().warning("私人房间回合重置失败: "
                            + result.message());
                }
            });
        }
        if (!willReset) {
            room.roundResetting = false;
        }
        PlatformScheduler.runLater(plugin, 10L, () -> {
            releaseDuelWatchers(room.id());
            if (room.closing()) {
                return;
            }
            for (UUID memberId : room.members()) {
                Player member = Bukkit.getPlayer(memberId);
                if (member != null && member.isOnline()) {
                    PlatformScheduler.runEntity(plugin, member, () -> {
                        if (member.isOnline() && !member.isDead() && roomOf(memberId) == room
                                && !room.closing() && !room.roundRunning() && !room.roundStarting()) {
                            clearSpectatorTarget(member);
                            plugin.game().enterPrivateLobby(member);
                        }
                    });
                }
            }
        });
    }

    public boolean close(Room room, String reason) {
        if (room == null || room.closing) {
            return false;
        }
        if (room.roundRunning() && room.duelRoom() && room.roundAlive.contains(room.owner)) {
            UUID winner = room.roundAlive.stream()
                    .filter(id -> !id.equals(room.owner))
                    .findFirst().orElse(null);
            UUID loser = room.owner;
            room.roundRunning = false;
            room.roundStarting = false;
            room.roundAlive.clear();
            room.ready.clear();
            room.spectators.clear();
            plugin.duels().onDuelFinished(room, winner, loser, "关闭房间");
        }
        plugin.bots().removeRoomBots(room.worldName);
        room.closing = true;
        room.roundRunning = false;
        room.roundStarting = false;
        room.roundResetting = false;
        rooms.remove(room.id);
        plugin.callApiEvent(new com.litebrawl.api.event.LiteBrawlRoomCloseEvent(
                plugin, room.id, room.ownerName()));
        releaseDuelWatchers(room.id());
        for (UUID id : room.members) {
            roomByPlayer.remove(id, room.id);
            Player player = Bukkit.getPlayer(id);
            if (player != null && player.isOnline()) {
                PlatformScheduler.runEntity(plugin, player, () -> {
                    plugin.game().prepareLobby(player);
                    Msg.info(player, plugin.settings().prefix(),
                            "<red>私人房间已关闭：%reason%</red>", "reason", reason);
                });
            }
        }
        PlatformScheduler.runLater(plugin, 20L, () -> unloadAndDelete(room, false));
        return true;
    }

    private void unloadAndDelete(Room room, boolean disabling) {
        unloadAndDelete(room, disabling, 0);
    }

    private void unloadAndDelete(Room room, boolean disabling, int attempt) {
        plugin.bots().removeRoomBots(room.worldName);
        World world = Bukkit.getWorld(room.worldName);
        if (world != null) {
            if (!disabling) {
                for (Player player : new ArrayList<>(world.getPlayers())) {
                    PlatformScheduler.runEntity(plugin, player,
                            () -> plugin.game().prepareLobby(player));
                }
            }
            if (!Bukkit.unloadWorld(world, false)) {
                if (!disabling && attempt < 5) {
                    PlatformScheduler.runLater(plugin, 20L,
                            () -> unloadAndDelete(room, false, attempt + 1));
                } else if (!disabling) {
                    plugin.getLogger().warning("私人房间世界无法卸载，保留临时目录: "
                            + room.worldName);
                }
                return;
            }
        }
        plugin.maps().unregisterRuntimeWorld(room.worldName);
        Path target = Bukkit.getWorldContainer().toPath().resolve(room.worldName);
        if (disabling) {
            try {
                deleteDirectory(target, Bukkit.getWorldContainer().toPath());
            } catch (IOException ignored) {
            }
        } else {
            PlatformScheduler.runAsync(plugin, () -> {
                try {
                    deleteDirectory(target, Bukkit.getWorldContainer().toPath());
                } catch (IOException ex) {
                    plugin.getLogger().warning("删除私人房间世界失败 " + target + ": " + ex.getMessage());
                }
            });
        }
    }

    private void tick() {
        if (stopping) {
            return;
        }
        long now = System.currentTimeMillis();
        long maxAge = plugin.settings().privateRoomMaxDurationMinutes() * 60_000L;
        long emptyTimeout = plugin.settings().privateRoomEmptyCloseSeconds() * 1000L;
        for (Room room : new ArrayList<>(rooms.values())) {
            // 刚创建时跨世界传送可能尚未完成，避免误判房主已离开。
            if (now - room.createdAt() < 5000L) {
                continue;
            }
            if (PlatformScheduler.isFolia()) {
                AtomicInteger online = new AtomicInteger();
                AtomicInteger pending = new AtomicInteger(room.members.size());
                if (pending.get() == 0) {
                    finishRoomTick(room, 0, now, maxAge, emptyTimeout);
                    continue;
                }
                for (UUID id : new ArrayList<>(room.members)) {
                    Player player = Bukkit.getPlayer(id);
                    if (player == null) {
                        boolean owner = room.owner.equals(id);
                        room.members.remove(id);
                        roomByPlayer.remove(id, room.id);
                        room.clearPlayer(id);
                        if (owner && !room.closing) {
                            close(room, "房主已离开");
                        }
                        if (pending.decrementAndGet() == 0) {
                            finishRoomTick(room, online.get(), now, maxAge, emptyTimeout);
                        }
                        continue;
                    }
                    Runnable retired = () -> {
                        boolean owner = room.owner.equals(id);
                        room.members.remove(id);
                        roomByPlayer.remove(id, room.id);
                        room.clearPlayer(id);
                        if (owner && !room.closing) {
                            close(room, "房主已离开");
                        }
                        if (pending.decrementAndGet() == 0) {
                            finishRoomTick(room, online.get(), now, maxAge, emptyTimeout);
                        }
                    };
                    PlatformScheduler.runEntityOrRetired(plugin, player, () -> {
                        if (player.isOnline()
                                && room.worldName.equals(player.getWorld().getName())) {
                            online.incrementAndGet();
                        } else {
                            boolean owner = room.owner.equals(id);
                            room.members.remove(id);
                            roomByPlayer.remove(id, room.id);
                            room.clearPlayer(id);
                            if (owner && !room.closing) {
                                close(room, "房主已离开");
                            }
                        }
                        if (pending.decrementAndGet() == 0) {
                            finishRoomTick(room, online.get(), now, maxAge, emptyTimeout);
                        }
                    }, retired);
                }
                continue;
            }
            int online = 0;
            for (UUID id : room.members) {
                Player player = Bukkit.getPlayer(id);
                if (player == null || !player.isOnline()
                        || !room.worldName.equals(player.getWorld().getName())) {
                    boolean owner = room.owner.equals(id);
                    room.members.remove(id);
                    roomByPlayer.remove(id, room.id);
                    room.clearPlayer(id);
                    if (owner && !room.closing) {
                        close(room, "房主已离开");
                    }
                    continue;
                }
                online++;
            }
            finishRoomTick(room, online, now, maxAge, emptyTimeout);
        }
    }

    private void finishRoomTick(Room room, int online, long now,
                                long maxAge, long emptyTimeout) {
        if (room.closing) {
            return;
        }
        if (online == 0) {
            if (room.emptySince == 0L) {
                room.emptySince = now;
            } else if (now - room.emptySince >= emptyTimeout) {
                close(room, "房间已空");
                return;
            }
        } else {
            room.emptySince = 0L;
        }
        if (now - room.createdAt >= maxAge) {
            close(room, "超过最大时长");
        }
    }

    private void releaseDuelWatchers(String roomId) {
        if (roomId == null) {
            return;
        }
        List<UUID> watchers = new ArrayList<>();
        for (Map.Entry<UUID, String> entry : duelWatchers.entrySet()) {
            if (roomId.equals(entry.getValue())
                    && duelWatchers.remove(entry.getKey(), roomId)) {
                watchers.add(entry.getKey());
            }
        }
        for (UUID id : watchers) {
            Player viewer = Bukkit.getPlayer(id);
            if (viewer != null && viewer.isOnline()) {
                PlatformScheduler.runEntity(plugin, viewer, () -> {
                    clearSpectatorTarget(viewer);
                    plugin.game().prepareLobby(viewer);
                    Msg.info(viewer, plugin.settings().prefix(),
                            "<gray>约战已结束，已返回大厅。</gray>");
                });
            }
        }
    }

    private String nextWorldName(Player leader) {
        String prefix = plugin.settings().privateRoomWorldPrefix();
        String owner = leader.getUniqueId().toString().substring(0, 8);
        String suffix = Integer.toString(sequence.incrementAndGet(), 36);
        String time = Long.toString(System.currentTimeMillis(), 36);
        String name = (prefix + owner + "_" + suffix + "_" + time)
                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_\\-]", "_");
        while (name.length() > 48) {
            name = name.substring(0, 48);
        }
        return name;
    }

    static String newJoinCode() {
        return UUID.randomUUID().toString().replace("-", "")
                .substring(0, 6).toUpperCase(Locale.ROOT);
    }

    private void cleanupCopiedWorld(String worldName, boolean immediate) {
        Path container = Bukkit.getWorldContainer().toPath().toAbsolutePath().normalize();
        Path target = container.resolve(worldName).normalize();
        Runnable cleanup = () -> {
            try {
                deleteDirectory(target, container);
            } catch (IOException ex) {
                plugin.getLogger().warning("删除私人房间目录失败 " + target
                        + ": " + ex.getMessage());
            }
        };
        if (immediate || !plugin.isEnabled()) {
            cleanup.run();
            return;
        }
        try {
            PlatformScheduler.runAsync(plugin, cleanup);
        } catch (RuntimeException ex) {
            cleanup.run();
        }
    }

    private void deliver(Player player, Consumer<Result> callback, Result result) {
        if (callback == null) {
            return;
        }
        if (player != null && player.isOnline()) {
            PlatformScheduler.runEntityOrRetired(plugin, player, () -> callback.accept(result),
                    () -> PlatformScheduler.run(plugin, () -> callback.accept(result)));
        } else {
            PlatformScheduler.run(plugin, () -> callback.accept(result));
        }
    }

    static void copyWorld(Path source, Path target, long maxBytes) throws IOException {
        if (source == null || target == null) {
            throw new IOException("世界目录无效");
        }
        if (Files.exists(target)) {
            deleteDirectory(target, target.getParent());
        }
        Path normalizedSource = source.toAbsolutePath().normalize();
        Path normalizedTarget = target.toAbsolutePath().normalize();
        long[] total = {0L};
        Files.walkFileTree(normalizedSource, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
                    throws IOException {
                if (Files.isSymbolicLink(dir)) {
                    throw new IOException("世界目录包含符号链接: " + dir);
                }
                Path relative = normalizedSource.relativize(dir);
                Files.createDirectories(normalizedTarget.resolve(relative));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                    throws IOException {
                if (Files.isSymbolicLink(file)) {
                    throw new IOException("世界目录包含符号链接: " + file);
                }
                String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
                if (name.equals("session.lock") || name.equals("uid.dat")) {
                    return FileVisitResult.CONTINUE;
                }
                long size = Files.size(file);
                total[0] += size;
                if (total[0] > maxBytes) {
                    throw new IOException("世界超过克隆大小上限");
                }
                Path destination = normalizedTarget.resolve(normalizedSource.relativize(file));
                Files.createDirectories(destination.getParent());
                Files.copy(file, destination,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static void deleteDirectory(Path target, Path allowedRoot) throws IOException {
        if (target == null || allowedRoot == null) {
            return;
        }
        Path root = allowedRoot.toAbsolutePath().normalize();
        Path normalized = target.toAbsolutePath().normalize();
        if (!normalized.startsWith(root) || normalized.equals(root)) {
            throw new IOException("拒绝删除允许目录之外的路径: " + target);
        }
        if (!Files.exists(normalized)) {
            return;
        }
        Files.walkFileTree(normalized, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                    throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc)
                    throws IOException {
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}

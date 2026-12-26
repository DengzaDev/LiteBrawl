package com.litebrawl.extensions.fullbag;

import com.litebrawl.compat.PlatformScheduler;
import com.litebrawl.room.PrivateRoomService;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** 私人房间会话战绩：击杀、死亡、胜场。房间关闭后自动清理。 */
public final class RoomStatsService implements Listener {

    public record Entry(UUID id, String name, int kills, int deaths, int wins) {
    }

    private static final class Record {
        private String name = "unknown";
        private int kills;
        private int deaths;
        private int wins;
    }

    private final FullInventoryRespawnExtension extension;
    private final Map<String, Map<UUID, Record>> rooms = new ConcurrentHashMap<>();
    private final java.util.Set<String> activeRounds = ConcurrentHashMap.newKeySet();
    private PlatformScheduler.Handle tickTask;
    private volatile boolean enabled;

    RoomStatsService(FullInventoryRespawnExtension extension) {
        this.extension = extension;
    }

    public void start() {
        enabled = true;
        tickTask = PlatformScheduler.runTimer(extension.plugin(), 20L, 20L, this::tick);
    }

    public void stop() {
        enabled = false;
        if (tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
        rooms.clear();
        activeRounds.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Player victim = event.getEntity();
        PrivateRoomService.Room room = extension.plugin().privateRooms().roomOf(
                victim.getUniqueId());
        if (room == null) {
            return;
        }
        Record victimRecord = record(room.id(), victim);
        victimRecord.deaths++;

        Player killer = victim.getKiller();
        if (killer != null && !killer.getUniqueId().equals(victim.getUniqueId())
                && room.members().contains(killer.getUniqueId())) {
            record(room.id(), killer).kills++;
        }
    }

    private void tick() {
        if (!enabled || extension.plugin().privateRooms() == null) {
            return;
        }
        for (PrivateRoomService.Room room : extension.plugin().privateRooms().rooms()) {
            if (room.closing()) {
                rooms.remove(room.id());
                activeRounds.remove(room.id());
                continue;
            }
            if (room.roundRunning()) {
                activeRounds.add(room.id());
                continue;
            }
            if (!activeRounds.remove(room.id())) {
                continue;
            }
            UUID winner = room.lastWinner();
            if (winner == null) {
                continue;
            }
            Player winnerPlayer = Bukkit.getPlayer(winner);
            String name = winnerPlayer == null ? "离线玩家" : winnerPlayer.getName();
            rooms.computeIfAbsent(room.id(), ignored -> new ConcurrentHashMap<>())
                    .computeIfAbsent(winner, ignored -> {
                        Record value = new Record();
                        value.name = name;
                        return value;
                    }).wins++;
        }
    }

    private Record record(String roomId, Player player) {
        Record value = rooms.computeIfAbsent(roomId, ignored -> new ConcurrentHashMap<>())
                .computeIfAbsent(player.getUniqueId(), ignored -> new Record());
        value.name = player.getName();
        return value;
    }

    public List<Entry> entries(String roomId) {
        Map<UUID, Record> records = rooms.getOrDefault(roomId, Map.of());
        List<Entry> entries = new ArrayList<>();
        for (Map.Entry<UUID, Record> record : records.entrySet()) {
            entries.add(new Entry(record.getKey(), record.getValue().name,
                    record.getValue().kills, record.getValue().deaths,
                    record.getValue().wins));
        }
        entries.sort(Comparator.comparingInt(Entry::wins).reversed()
                .thenComparing(Comparator.comparingInt(Entry::kills).reversed())
                .thenComparingInt(Entry::deaths));
        return List.copyOf(entries);
    }

    public void reset(String roomId) {
        rooms.remove(roomId);
        activeRounds.remove(roomId);
    }

    public Map<String, Integer> summary(String roomId) {
        Map<String, Integer> values = new LinkedHashMap<>();
        for (Entry entry : entries(roomId)) {
            values.merge("wins", entry.wins(), Integer::sum);
            values.merge("kills", entry.kills(), Integer::sum);
            values.merge("deaths", entry.deaths(), Integer::sum);
        }
        return values;
    }
}
